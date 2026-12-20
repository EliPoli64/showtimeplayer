package com.showtimeplayer.ui.screens.player

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.showtimeplayer.app.PracticeApplication
import com.showtimeplayer.data.db.entity.MetronomeRegion
import com.showtimeplayer.data.db.entity.TrackEntity
import com.showtimeplayer.data.db.entity.TrackTuningEntity
import com.showtimeplayer.data.preferences.SavedPlaybackState
import com.showtimeplayer.data.repository.MetronomeLayerWithRegions
import com.showtimeplayer.data.repository.PresetWithLayers
import com.showtimeplayer.player.service.PlaybackService
import com.showtimeplayer.ui.screens.presets.MAX_CLICK_LEAD_MS
import com.showtimeplayer.ui.screens.presets.MAX_PITCH_SEMITONES
import com.showtimeplayer.ui.screens.presets.MAX_PLAYBACK_RATE
import com.showtimeplayer.ui.screens.presets.MIN_PLAYBACK_RATE
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

data class PlayerUiState(
    val currentTrack: TrackEntity? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val isBuffering: Boolean = false,
    val error: String? = null,
    val queue: List<TrackEntity> = emptyList(),
    val currentQueueIndex: Int = -1,
    val isCountInActive: Boolean = false,
    val presetName: String? = null,
    val presetSummary: String? = null,
    val playbackRate: Float = 1.0f,
    // Effective pitch shift in semitones; while linked it is derived from playbackRate, so both
    // sliders always describe the same audio result.
    val pitchSemitones: Float = 0f,
    val isPitchLinked: Boolean = false,
)

class PlayerViewModel(application: Application) : AndroidViewModel(application) {

    private lateinit var mediaController: MediaController
    private var listener: PlayerListener? = null
    private val _uiState = MutableStateFlow(PlayerUiState())
    val uiState: StateFlow<PlayerUiState> = _uiState.asStateFlow()

    private val app = application as PracticeApplication

    private val metronomeEngine = app.metronomeEngine
    private val trackRepository = app.trackRepository
    private val trackTuningRepository = app.trackTuningRepository
    private val playbackStatePreferences = app.playbackStatePreferences
    private val audioPreferences = app.audioPreferences
    private val applicationScope = app.applicationScope

    private val queueTracks = mutableListOf<TrackEntity>()
    private var countInJob: Job? = null
    private var songStartTimeNs: Long = 0L
    private var isCountInActive: Boolean = false
    private var isPaused: Boolean = false
    private var pauseAccumulatedNs: Long = 0L
    private var lastResumeNs: Long = 0L
    private var metronomeActiveStreams = mutableSetOf<Int>()
    private var activePlaybackRate: Float = 1.0f
    // Pitch offset (semitones) the linked sliders keep: pitch = anchor + 12*log2(rate).
    private var linkAnchorSemitones: Float = 0f
    private var tuningRevision = 0
    private var tuningTrackId: Long? = null
    private var activePresetTrack: TrackEntity? = null
    private var activePreset: PresetWithLayers? = null
    private var presetSongStartMs = 0L
    private var presetCountInDurationMs = 0L
    private var activeEnabledLayers: List<MetronomeLayerWithRegions> = emptyList()
    // Media position at which the current count-in sequence began, so seeking re-syncs
    // the metronome ("load on beat") instead of losing it.
    private var seekBaseMs = 0L
    // Restoring is a cold-start concern only; it must never run over an active session.
    private var hasRestoredPlayback = false
    private val isSaveInFlight = AtomicBoolean(false)

    @Volatile
    private var isSavePending = false
    private var progressTicks = 0

    private val tuningChangeSignal = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_LATEST,
    )

    init {
        val sessionToken = SessionToken(
            application,
            android.content.ComponentName(application, PlaybackService::class.java),
        )

        val controllerFuture = MediaController.Builder(application, sessionToken)
            .buildAsync()

        viewModelScope.launch {
            mediaController = withContext(Dispatchers.IO) {
                controllerFuture.get()
            }
            listener = PlayerListener()
            mediaController.addListener(listener!!)
            startProgressUpdates()
            metronomeEngine.initialize()
            restoreSavedPlayback()
        }

        viewModelScope.launch {
            tuningChangeSignal
                .collectLatest {
                    delay(100)
                    applyTuning()
                }
        }
    }

    fun playTrack(track: TrackEntity) {
        activePreset = null
        activePresetTrack = null
        playTrackAsQueue(listOf(track), 0)
    }

    fun playWithLayers(track: TrackEntity, presetWithLayers: PresetWithLayers) {
        startPresetPlayback(track, presetWithLayers, keepMetronomeWarm = false)
    }

    private fun restartActivePresetFromBeginning() {
        val track = activePresetTrack ?: return
        val preset = activePreset ?: return
        startPresetPlayback(track, preset, keepMetronomeWarm = true)
    }

    private fun startPresetPlayback(
        track: TrackEntity,
        presetWithLayers: PresetWithLayers,
        keepMetronomeWarm: Boolean,
    ) {
        cancelMetronome(stopEngine = !keepMetronomeWarm)
        isCountInActive = false
        isPaused = false
        pauseAccumulatedNs = 0L
        songStartTimeNs = 0L
        presetSongStartMs = 0L
        presetCountInDurationMs = 0L

        if (!::mediaController.isInitialized) return

        val enabledLayers = presetWithLayers.layers.filter { it.layer.enabled && it.regions.isNotEmpty() }
        val songOffsetMs = presetWithLayers.preset.songOffsetMs.coerceAtLeast(0L)
        val firstCountIn = enabledLayers.flatMap { it.regions }
            .filter { it.countInBars > 0 && it.bpm > 0 && it.timeSignatureNum > 0 }
            .minByOrNull { it.startMs }
        val leadingDownbeat = firstCountIn?.startMs?.coerceAtLeast(0L) ?: 0L
        presetCountInDurationMs = firstCountIn?.let {
            (it.countInBars * it.timeSignatureNum * 60_000.0 / it.bpm).toLong()
        } ?: 0L
        presetSongStartMs = maxOf(songOffsetMs, leadingDownbeat, presetCountInDurationMs)

        val preset = presetWithLayers.preset
        activeEnabledLayers = enabledLayers
        seekBaseMs = 0L
        activePresetTrack = track
        activePreset = presetWithLayers

        mediaController.pause()
        mediaController.stop()
        queueTracks.clear()
        queueTracks.add(track)

        val presetRate = preset.playbackRate.coerceIn(MIN_PLAYBACK_RATE, MAX_PLAYBACK_RATE)
        val presetPitch = preset.pitchOffsetSemitones
            .coerceIn(-MAX_PITCH_SEMITONES, MAX_PITCH_SEMITONES)
            .toFloat()
        linkAnchorSemitones = if (preset.pitchFollowsSpeed) presetPitch else 0f

        _uiState.update {
            it.copy(
                currentTrack = track,
                error = null,
                queue = listOf(track),
                currentQueueIndex = 0,
                positionMs = -minOf(presetSongStartMs, presetCountInDurationMs),
                isCountInActive = false,
                presetName = preset.name,
                presetSummary = presetSummary(preset),
                playbackRate = presetRate,
                pitchSemitones = if (preset.pitchFollowsSpeed) {
                    presetPitch + semitonesForRate(presetRate)
                } else {
                    presetPitch
                },
                isPitchLinked = preset.pitchFollowsSpeed,
            )
        }
        applyTuning()
        persistTrackTuning(track.id)

        mediaController.setMediaItems(listOf(trackToMediaItem(track)), 0, 0L)
        mediaController.prepare()
        mediaController.pause()

        if (enabledLayers.isEmpty() && songOffsetMs <= 0) {
            mediaController.play()
            return
        }

        countInJob = viewModelScope.launch {
            if (!awaitReady()) {
                _uiState.update { it.copy(error = "Playback did not become ready") }
                return@launch
            }
            startCountInScheduling()

            // Start the song audio after any leading count-in, so the sequence plays
            // count-in first, then the track (not the track overlapping the count-in).
            if (presetSongStartMs > 0) {
                preciseDelay(presetSongStartMs)
            }
            if (!isPaused) {
                mediaController.play()
            }
        }
    }

    private suspend fun startCountInScheduling() {
        val countInRegions = activeEnabledLayers.flatMap { it.regions }
            .filter { it.bpm > 0 && it.countInBars > 0 && it.timeSignatureNum > 0 }
        isCountInActive = countInRegions.isNotEmpty()
        _uiState.update { it.copy(isCountInActive = isCountInActive) }

        val manualAdjustmentMs = if (isCountInActive) {
            audioPreferences.metronomeLatencyAdjustmentMs.first()
        } else {
            0
        }
        val sampleRate: Int
        val sampleBase: Long
        if (isCountInActive) {
            val streamWasRunning = metronomeEngine.isRunning
            metronomeEngine.start()
            if (!streamWasRunning) delay(BLUETOOTH_STREAM_WARMUP_MS)
            sampleRate = metronomeEngine.sampleRate().takeIf { it > 0 } ?: 44100
            sampleBase = metronomeEngine.sampleCount()
        } else {
            sampleRate = metronomeEngine.sampleRate().takeIf { it > 0 } ?: 44100
            sampleBase = 0L
        }
        songStartTimeNs = System.nanoTime()
        lastResumeNs = songStartTimeNs

        if (!isCountInActive) return
        val leadMs = (metronomeEngine.latencyMs().toLong() + manualAdjustmentMs)
            .coerceIn(-MAX_CLICK_LEAD_MS, MAX_CLICK_LEAD_MS)
        for (region in countInRegions) {
            scheduleRegion(region, sampleBase, sampleRate, leadMs)
        }
    }

    private fun scheduleRegion(
        region: MetronomeRegion,
        sampleBase: Long,
        sampleRate: Int,
        leadMs: Long,
    ) {
        val countInDurationMs = (
            region.countInBars * 60_000.0 * region.timeSignatureNum / region.bpm
        ).toLong()
        val startMediaMs = (region.startMs - seekBaseMs - countInDurationMs - leadMs)
            .coerceAtLeast(0L)
        val startWallMs = startMediaMs / activePlaybackRate
        val startSample = sampleBase + (startWallMs * sampleRate / 1000.0).toLong()
        val clip = metronomeEngine.renderCountInClip(
            sampleRate = sampleRate,
            playbackRate = activePlaybackRate,
            bpm = region.bpm,
            timeSigNum = region.timeSignatureNum,
            countInBars = region.countInBars,
            volume = region.volume,
        )
        if (clip.isNotEmpty()) {
            val id = region.id.toInt()
            metronomeEngine.addClip(id, clip, startSample, 1.0f)
            metronomeActiveStreams.add(id)
        }
    }

    private fun elapsedMsSinceStart(): Long {
        if (songStartTimeNs <= 0) return 0
        val elapsedNs = System.nanoTime() - songStartTimeNs - pauseAccumulatedNs
        return (elapsedNs / 1_000_000.0 * activePlaybackRate).toLong().coerceAtLeast(0)
    }

    private suspend fun preciseDelay(targetMs: Long) {
        while (true) {
            if (isPaused) {
                delay(10)
                continue
            }
            val elapsed = elapsedMsSinceStart()
            val remaining = targetMs - elapsed
            if (remaining <= 0) break
            delay(remaining.coerceAtMost(10))
        }
    }

    private fun cancelMetronome(stopEngine: Boolean = true) {
        countInJob?.cancel()
        countInJob = null
        isCountInActive = false
        for (id in metronomeActiveStreams) {
            metronomeEngine.removeClip(id)
        }
        metronomeActiveStreams.clear()
        if (stopEngine) metronomeEngine.stop()
    }

    private suspend fun awaitReady(timeoutMs: Long = 5000): Boolean {
        if (!::mediaController.isInitialized) return false
        if (mediaController.playbackState == Player.STATE_READY) return true

        val deferred = CompletableDeferred<Unit>()
        val readyListener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    deferred.complete(Unit)
                }
            }
        }
        mediaController.addListener(readyListener)
        return try {
            withTimeout(timeoutMs) {
                deferred.await()
            }
            true
        } catch (_: TimeoutCancellationException) {
            false
        } finally {
            mediaController.removeListener(readyListener)
        }
    }

    fun playTrackAsQueue(tracks: List<TrackEntity>, startIndex: Int) {
        if (!::mediaController.isInitialized || tracks.isEmpty()) return

        activePreset = null
        activePresetTrack = null
        cancelMetronome()
        isCountInActive = false
        isPaused = false
        pauseAccumulatedNs = 0L
        resetTuning()

        applyQueue(tracks, startIndex, 0L)
        restoreTrackTuning(tracks[startIndex.coerceIn(0, tracks.lastIndex)])

        mediaController.prepare()
        mediaController.play()
    }

    /**
     * Replaces the queue with [tracks] and points the controller at [startIndex] / [positionMs].
     * Leaves playback state alone — callers decide whether to prepare, play, or pause.
     */
    private fun applyQueue(tracks: List<TrackEntity>, startIndex: Int, positionMs: Long) {
        val safeIndex = startIndex.coerceIn(0, tracks.lastIndex)

        queueTracks.clear()
        queueTracks.addAll(tracks)

        _uiState.update {
            it.copy(
                currentTrack = tracks[safeIndex],
                error = null,
                queue = tracks.toList(),
                currentQueueIndex = safeIndex,
                positionMs = positionMs,
                isCountInActive = false,
                presetName = null,
                presetSummary = null,
            )
        }

        mediaController.setMediaItems(tracks.map { trackToMediaItem(it) }, safeIndex, positionMs)
    }

    /**
     * Rebuilds the previous session from disk on a cold start, left paused at the saved
     * position so nothing starts playing on its own. Preset sessions are restored as plain
     * playback — a preset's tempo/pitch/count-in is intentionally not reapplied.
     */
    private suspend fun restoreSavedPlayback() {
        if (hasRestoredPlayback) return
        hasRestoredPlayback = true

        if (!::mediaController.isInitialized) return
        // Never clobber a session that is already live (e.g. the service outlived the UI).
        if (mediaController.mediaItemCount != 0 || _uiState.value.currentTrack != null) return

        val saved = playbackStatePreferences.state.first() ?: return
        if (saved.trackIds.isEmpty()) return

        val tracks = trackRepository.getTracksByIds(saved.trackIds)
        if (tracks.isEmpty()) {
            // Every saved track is gone; don't leave a record we can never restore again.
            playbackStatePreferences.clear()
            return
        }

        // Re-anchor on the track that was actually current, in case the queue shrank.
        val startIndex = tracks.indexOfFirst { it.id == saved.currentTrackId }
            .takeIf { it >= 0 }
            ?: saved.currentIndex.coerceIn(0, tracks.lastIndex)

        applyQueue(tracks, startIndex, saved.positionMs)
        resetTuning()
        restoreTrackTuningFromDatabase(tracks[startIndex])
        mediaController.prepare()
        mediaController.pause()
    }

    private fun persistTrackTuning(trackId: Long? = _uiState.value.currentTrack?.id) {
        val id = trackId ?: return
        if (id <= 0L) return
        val state = _uiState.value
        val tuning = TrackTuningEntity(
            trackId = id,
            playbackRate = state.playbackRate,
            pitchSemitones = state.pitchSemitones,
            isPitchLinked = state.isPitchLinked,
        )
        if (_uiState.value.currentTrack?.id == id) tuningTrackId = id
        applicationScope.launch { trackTuningRepository.save(tuning) }
    }

    private fun restoreTrackTuning(track: TrackEntity) {
        viewModelScope.launch { restoreTrackTuningFromDatabase(track) }
    }

    private suspend fun restoreTrackTuningFromDatabase(track: TrackEntity) {
        val revision = tuningRevision
        val tuning = trackTuningRepository.getForTrack(track.id)
        if (
            _uiState.value.currentTrack?.id != track.id ||
            activePreset != null ||
            revision != tuningRevision
        ) return

        val rate = (tuning?.playbackRate ?: 1.0f).coerceIn(MIN_PLAYBACK_RATE, MAX_PLAYBACK_RATE)
        val pitch = (tuning?.pitchSemitones ?: 0f)
            .coerceIn(-MAX_PITCH_SEMITONES.toFloat(), MAX_PITCH_SEMITONES.toFloat())
        val linked = tuning?.isPitchLinked ?: false
        tuningTrackId = track.id
        linkAnchorSemitones = if (linked) pitch - semitonesForRate(rate) else 0f
        _uiState.update {
            it.copy(
                playbackRate = rate,
                pitchSemitones = pitch,
                isPitchLinked = linked,
            )
        }
        applyTuning()
    }

    /**
     * Snapshots the current queue, track and position to disk. Writes are fire-and-forget on the
     * application scope so they survive `onCleared`. DataStore serialises writes internally, but
     * this keeps at most one of ours in flight; a call arriving mid-write is re-run afterwards so
     * the newest state is never dropped.
     */
    private fun persistPlaybackState() {
        if (!::mediaController.isInitialized) return

        if (!isSaveInFlight.compareAndSet(false, true)) {
            isSavePending = true
            return
        }

        // Snapshot synchronously; the controller may be released before the write lands.
        val trackIds = queueTracks.map { it.id }
        val currentIndex =
            if (trackIds.isEmpty()) -1 else mediaController.currentMediaItemIndex.coerceIn(0, trackIds.lastIndex)
        val currentTrackId = trackIds.getOrNull(currentIndex)
        val positionMs = max(0L, mediaController.currentPosition)

        applicationScope.launch {
            try {
                if (currentTrackId == null) {
                    // Queue emptied (or cleared): nothing left to remember.
                    playbackStatePreferences.clear()
                } else {
                    playbackStatePreferences.save(
                        SavedPlaybackState(
                            trackIds = trackIds,
                            currentIndex = currentIndex,
                            currentTrackId = currentTrackId,
                            positionMs = positionMs,
                        )
                    )
                }
            } finally {
                isSaveInFlight.set(false)
                if (isSavePending) {
                    isSavePending = false
                    persistPlaybackState()
                }
            }
        }
    }

    /** Called when the UI goes to the background, the last reliable chance to record state. */
    fun onAppBackgrounded() {
        persistPlaybackState()
        if (tuningTrackId == _uiState.value.currentTrack?.id) persistTrackTuning()
    }

    fun addToQueue(track: TrackEntity) {
        if (!::mediaController.isInitialized) return

        val mediaItem = trackToMediaItem(track)
        mediaController.addMediaItem(mediaItem)
        queueTracks.add(track)
        syncQueueFromController()
    }

    fun removeFromQueue(index: Int) {
        if (!::mediaController.isInitialized) return
        if (index < 0 || index >= mediaController.mediaItemCount) return

        mediaController.removeMediaItem(index)
        if (index < queueTracks.size) {
            queueTracks.removeAt(index)
        }

        if (mediaController.mediaItemCount == 0) {
            queueTracks.clear()
            _uiState.update {
                it.copy(
                    currentTrack = null,
                    queue = emptyList(),
                    currentQueueIndex = -1,
                    isPlaying = false,
                )
            }
            return
        }

        syncQueueFromController()
    }

    fun clearQueue() {
        if (!::mediaController.isInitialized) return
        cancelMetronome()
        activePreset = null
        activePresetTrack = null
        mediaController.clearMediaItems()
        queueTracks.clear()
        resetTuning()
        _uiState.update {
            it.copy(
                currentTrack = null,
                queue = emptyList(),
                currentQueueIndex = -1,
                isPlaying = false,
                positionMs = 0L,
                durationMs = 0L,
                isCountInActive = false,
                presetName = null,
                presetSummary = null,
            )
        }
    }

    fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        if (!::mediaController.isInitialized) return
        if (fromIndex == toIndex) return
        if (fromIndex < 0 || fromIndex >= mediaController.mediaItemCount) return
        if (toIndex < 0 || toIndex >= mediaController.mediaItemCount) return

        val item = queueTracks.removeAt(fromIndex)
        queueTracks.add(toIndex, item)

        mediaController.moveMediaItem(fromIndex, toIndex)
        syncQueueFromController()
    }

    fun togglePlayPause() {
        if (!::mediaController.isInitialized) return
        if (mediaController.isPlaying) {
            mediaController.pause()
            if (isCountInActive) {
                isPaused = true
                pauseAccumulatedNs += System.nanoTime() - lastResumeNs
                metronomeEngine.stop()
            }
        } else {
            // If playback errored or reached the end, play() alone is a no-op: we must
            // re-prepare before the controller will resume.
            when (mediaController.playbackState) {
                Player.STATE_ENDED -> {
                    mediaController.seekTo(0)
                    mediaController.prepare()
                }
                Player.STATE_IDLE -> {
                    mediaController.seekTo(max(0, mediaController.currentPosition))
                    mediaController.prepare()
                }
            }
            mediaController.play()
            if (isCountInActive) {
                isPaused = false
                lastResumeNs = System.nanoTime()
                metronomeEngine.start()
            }
        }
    }

    // -- Tempo / pitch --

    fun setPlaybackRate(rate: Float) {
        commitTuning(rate, _uiState.value.pitchSemitones)
    }

    fun setPitchSemitones(semitones: Float) {
        val state = _uiState.value
        if (state.isPitchLinked) {
            commitTuning(rateForSemitones(semitones - linkAnchorSemitones), semitones)
        } else {
            commitTuning(state.playbackRate, semitones)
        }
    }

    fun setPitchLinked(linked: Boolean) {
        val state = _uiState.value
        if (state.isPitchLinked == linked) return
        tuningRevision++
        if (linked) {
            // Anchor on the pitch that is already audible, so linking never changes the sound.
            linkAnchorSemitones = state.pitchSemitones - semitonesForRate(state.playbackRate)
        }
        _uiState.update { it.copy(isPitchLinked = linked) }
        persistTrackTuning()
    }

    fun resetTuningAndPersist() {
        resetTuning()
        persistTrackTuning()
    }

    fun resetTuning() {
        tuningRevision++
        tuningTrackId = null
        linkAnchorSemitones = 0f
        val previousRate = _uiState.value.playbackRate
        _uiState.update { it.copy(playbackRate = 1.0f, pitchSemitones = 0f) }
        reanchorCountInClock(previousRate, 1.0f)
        applyTuning()
    }

    private fun commitTuning(rate: Float, pitch: Float) {
        tuningRevision++
        val state = _uiState.value
        val clampedRate = rate.coerceIn(MIN_PLAYBACK_RATE, MAX_PLAYBACK_RATE)
        val newPitch = if (state.isPitchLinked) {
            linkAnchorSemitones + semitonesForRate(clampedRate)
        } else {
            pitch.coerceIn(-MAX_PITCH_SEMITONES.toFloat(), MAX_PITCH_SEMITONES.toFloat())
        }
        if (state.playbackRate == clampedRate && state.pitchSemitones == newPitch) return

        _uiState.update { it.copy(playbackRate = clampedRate, pitchSemitones = newPitch) }
        reanchorCountInClock(state.playbackRate, clampedRate)
        tuningChangeSignal.tryEmit(Unit)
        persistTrackTuning()
    }

    private fun applyTuning() {
        if (!::mediaController.isInitialized) return
        val state = _uiState.value
        activePlaybackRate = state.playbackRate
        mediaController.setPlaybackParameters(
            PlaybackParameters(state.playbackRate, rateForSemitones(state.pitchSemitones)),
        )
    }

    // The count-in clock scales wall time by the rate, so a rate change would jump every pending
    // delay (count-in clicks, song start). Shift the clock to keep elapsed media time continuous.
    private fun reanchorCountInClock(previousRate: Float, newRate: Float) {
        if (previousRate == newRate || !isCountInActive || songStartTimeNs <= 0L) return
        val now = System.nanoTime()
        val wallElapsedNs = now - songStartTimeNs - pauseAccumulatedNs
        if (wallElapsedNs <= 0L) return
        val correctedNs = (wallElapsedNs.toDouble() * previousRate / newRate).toLong().coerceAtLeast(0L)
        songStartTimeNs = now - pauseAccumulatedNs - correctedNs
    }

    private fun semitonesForRate(rate: Float): Float = (12.0 * log2(rate.toDouble())).toFloat()

    private fun rateForSemitones(semitones: Float): Float = 2.0.pow(semitones / 12.0).toFloat()

    fun seekTo(positionMs: Long) {
        if (!::mediaController.isInitialized) return
        val clamped = positionMs.coerceIn(0L, max(0L, mediaController.duration))
        mediaController.seekTo(clamped)
        _uiState.update { it.copy(positionMs = clamped) }

        if (activePreset != null) {
            // Re-sync the metronome to the new position so count-ins stay on beat.
            seekBaseMs = clamped
            cancelMetronome()
            countInJob = viewModelScope.launch {
                if (!awaitReady()) {
                    _uiState.update { it.copy(error = "Playback did not become ready") }
                    return@launch
                }
                startCountInScheduling()
            }
        } else {
            cancelMetronome()
        }
    }

    fun skipToPrevious() {
        if (!::mediaController.isInitialized || mediaController.mediaItemCount == 0) return
        val preset = activePreset
        val track = activePresetTrack
        if (preset != null && track != null) {
            restartActivePresetFromBeginning()
            return
        }

        val currentIndex = mediaController.currentMediaItemIndex
        val currentPositionMs = mediaController.currentPosition.coerceAtLeast(0L)
        if (currentPositionMs < PREVIOUS_TRACK_GRACE_MS && currentIndex > 0) {
            mediaController.seekTo(currentIndex - 1, 0L)
        } else {
            mediaController.seekTo(0L)
        }
        _uiState.update { it.copy(positionMs = 0L) }
    }

    fun skipToNext() {
        if (!::mediaController.isInitialized) return
        mediaController.seekToNext()
    }

    fun seekToQueueItem(index: Int) {
        if (!::mediaController.isInitialized) return
        if (index < 0 || index >= mediaController.mediaItemCount) return
        mediaController.seekTo(index, 0L)
        syncQueueFromController()
    }

    private fun syncQueueFromController() {
        if (!::mediaController.isInitialized) return
        val currentIdx = mediaController.currentMediaItemIndex
        val count = mediaController.mediaItemCount

        val tracks = queueTracks.take(count)
        val currentTrack = tracks.getOrNull(currentIdx)

        _uiState.update {
            it.copy(
                queue = tracks,
                currentQueueIndex = currentIdx,
                currentTrack = currentTrack,
            )
        }
    }

    private fun trackToMediaItem(track: TrackEntity): MediaItem {
        return MediaItem.Builder()
            .setMediaId(track.uri)
            .setUri(Uri.parse(track.uri))
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(track.title)
                    .setArtist(track.artist)
                    .setAlbumTitle(track.album)
                    .build(),
            )
            .build()
    }

    private fun presetSummary(preset: com.showtimeplayer.data.db.entity.PresetEntity): String {
        val speed = "${(preset.playbackRate * 100).roundToInt()}%"
        val pitch = preset.pitchOffsetSemitones
        val pitchText = when {
            pitch > 0 -> " • +$pitch st"
            pitch < 0 -> " • $pitch st"
            else -> ""
        }
        val tape = if (preset.pitchFollowsSpeed) " • tape" else ""
        return "$speed$pitchText$tape"
    }

    private fun startProgressUpdates() {
        viewModelScope.launch {
            while (true) {
                if (::mediaController.isInitialized && mediaController.isPlaying) {
                    _uiState.update {
                        it.copy(
                            positionMs = max(0, mediaController.currentPosition),
                            durationMs = max(0, mediaController.duration),
                            isPlaying = true,
                            isBuffering = false,
                        )
                    }
                    progressTicks++
                    // onCleared() is not reliable when the process is killed, so checkpoint
                    // the position periodically while playing.
                    if (progressTicks >= TICKS_PER_CHECKPOINT) {
                        progressTicks = 0
                        persistPlaybackState()
                    }
                } else if (
                    activePreset != null &&
                    !isPaused &&
                    songStartTimeNs > 0L &&
                    ::mediaController.isInitialized &&
                    mediaController.playbackState != Player.STATE_ENDED
                ) {
                    val elapsedMs = elapsedMsSinceStart()
                    val remainingMs = (presetSongStartMs - elapsedMs).coerceAtLeast(0L)
                    val countInPositionMs = if (presetCountInDurationMs > 0L) {
                        -minOf(remainingMs, presetCountInDurationMs)
                    } else {
                        0L
                    }
                    _uiState.update {
                        it.copy(
                            positionMs = countInPositionMs,
                            durationMs = max(0, mediaController.duration),
                            isPlaying = isCountInActive,
                            isBuffering = false,
                        )
                    }
                }
                delay(200)
            }
        }
    }

    private inner class PlayerListener : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _uiState.update { it.copy(isPlaying = isPlaying) }
            // Covers both pausing and the track ending. Buffering also reports false, so only
            // record a position the player actually settled on.
            if (!isPlaying && mediaController.playbackState == Player.STATE_READY) {
                persistPlaybackState()
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_BUFFERING -> {
                    _uiState.update { it.copy(isBuffering = true) }
                }
                Player.STATE_READY -> {
                    _uiState.update {
                        it.copy(
                            isBuffering = false,
                            durationMs = if (::mediaController.isInitialized) max(0, mediaController.duration) else 0L,
                        )
                    }
                }
                Player.STATE_ENDED -> {
                    cancelMetronome()
                    isCountInActive = false
                    _uiState.update {
                        it.copy(isPlaying = false, positionMs = 0L, isCountInActive = false)
                    }
                }
                Player.STATE_IDLE -> {
                    _uiState.update { it.copy(isBuffering = false) }
                }
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            syncQueueFromController()
            persistPlaybackState()
            if (activePreset == null) {
                _uiState.value.currentTrack?.let(::restoreTrackTuning)
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            _uiState.update {
                it.copy(error = error.message ?: "Playback error", isPlaying = false)
            }
        }
    }

    override fun onCleared() {
        cancelMetronome()
        // Must snapshot the position before the controller goes away.
        persistPlaybackState()
        if (tuningTrackId == _uiState.value.currentTrack?.id) persistTrackTuning()
        listener?.let { mediaController.removeListener(it) }
        mediaController.release()
        super.onCleared()
    }

    private companion object {
        const val PREVIOUS_TRACK_GRACE_MS = 5_000L
        const val BLUETOOTH_STREAM_WARMUP_MS = 200L
        // 200ms progress tick x 25 ~= a checkpoint every 5 seconds while playing.
        const val TICKS_PER_CHECKPOINT = 25
    }

    class Factory(private val application: Application) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
            return PlayerViewModel(application) as T
        }
    }
}
