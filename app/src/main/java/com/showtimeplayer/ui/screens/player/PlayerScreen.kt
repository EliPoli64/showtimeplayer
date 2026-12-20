package com.showtimeplayer.ui.screens.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.SubcomposeAsyncImage
import coil.request.ImageRequest
import com.showtimeplayer.ui.screens.presets.MAX_PITCH_SEMITONES
import com.showtimeplayer.ui.screens.presets.MAX_PLAYBACK_RATE
import com.showtimeplayer.ui.screens.presets.MIN_PLAYBACK_RATE
import com.showtimeplayer.util.formatDurationMs
import kotlin.math.abs
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(viewModel: PlayerViewModel) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var showQueueSheet by remember { mutableStateOf(false) }
    var showTuningDialog by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Player") },
            )
        },
        contentWindowInsets = WindowInsets(0.dp, 0.dp, 0.dp, 0.dp),
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            if (uiState.currentTrack == null) {
                Text(
                    text = "Select a track from the library to start playing",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                return@Column
            }

            // Album art
            SubcomposeAsyncImage(
                model = ImageRequest.Builder(context)
                    .data(uiState.currentTrack?.albumArtUri)
                    .crossfade(true)
                    .build(),
                contentDescription = "Album art",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxWidth(0.7f)
                    .aspectRatio(1f)
                    .clip(RoundedCornerShape(12.dp)),
                loading = {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.7f)
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(12.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator()
                    }
                },
                error = {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.7f)
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(12.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.MusicNote,
                            contentDescription = null,
                            modifier = Modifier.size(64.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
            )

            Spacer(modifier = Modifier.height(24.dp))

            // Title
            Text(
                text = uiState.currentTrack?.title ?: "Unknown title",
                style = MaterialTheme.typography.headlineSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(modifier = Modifier.height(4.dp))

            // Artist
            Text(
                text = uiState.currentTrack?.artist ?: "Unknown artist",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )

            // Preset banner
            uiState.presetName?.let { presetName ->
                Spacer(modifier = Modifier.height(16.dp))
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    ),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Tune,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Preset",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = presetName,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            uiState.presetSummary?.let {
                                Text(
                                    text = it,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(24.dp))

            // Progress slider
            Slider(
                value = if (uiState.durationMs > 0) {
                    uiState.positionMs.toFloat() / uiState.durationMs.toFloat()
                } else {
                    0f
                },
                onValueChange = { fraction ->
                    viewModel.seekTo((fraction * uiState.durationMs).toLong())
                },
                modifier = Modifier.fillMaxWidth(),
                colors = SliderDefaults.colors(
                    thumbColor = MaterialTheme.colorScheme.primary,
                    activeTrackColor = MaterialTheme.colorScheme.primary,
                ),
            )

            // Time labels
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                val positionText = if (uiState.isCountInActive && uiState.positionMs < uiState.beat1Ms) {
                    val remaining = uiState.beat1Ms - uiState.positionMs
                    "-%d:%02d".format(remaining / 60000, (remaining / 1000) % 60)
                } else {
                    uiState.positionMs.formatDurationMs()
                }
                Text(
                    text = positionText,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (uiState.isCountInActive) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = uiState.durationMs.formatDurationMs(),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // Count-in running indicator
            if (uiState.isCountInActive) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Count-in running…",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Playback controls
            Row(
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                // Tempo and pitch (speed)
                IconButton(
                    onClick = { showTuningDialog = true },
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Speed,
                        contentDescription = "Tempo and pitch",
                        modifier = Modifier.size(32.dp),
                    )
                }

                Spacer(modifier = Modifier.width(16.dp))

                IconButton(
                    onClick = viewModel::skipToPrevious,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.SkipPrevious,
                        contentDescription = "Previous",
                        modifier = Modifier.size(32.dp),
                    )
                }

                Spacer(modifier = Modifier.width(16.dp))

                IconButton(
                    onClick = viewModel::togglePlayPause,
                    modifier = Modifier.size(64.dp),
                ) {
                    if (uiState.isBuffering) {
                        CircularProgressIndicator(modifier = Modifier.size(32.dp))
                    } else {
                        Icon(
                            imageVector = if (uiState.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = if (uiState.isPlaying) "Pause" else "Play",
                            modifier = Modifier.size(48.dp),
                        )
                    }
                }

                Spacer(modifier = Modifier.width(16.dp))

                IconButton(
                    onClick = viewModel::skipToNext,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.SkipNext,
                        contentDescription = "Next",
                        modifier = Modifier.size(32.dp),
                    )
                }

                Spacer(modifier = Modifier.width(16.dp))

                // Queue button
                IconButton(
                    onClick = { showQueueSheet = true },
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                        contentDescription = "Queue",
                        modifier = Modifier.size(28.dp),
                    )
                }
            }

            // Error display
            uiState.error?.let { error ->
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }

    if (showQueueSheet) {
        PlayerQueueSheet(
            uiState = uiState,
            onDismiss = { showQueueSheet = false },
            onTrackClick = { index ->
                viewModel.seekToQueueItem(index)
            },
            onRemoveTrack = { index ->
                viewModel.removeFromQueue(index)
            },
            onClearQueue = {
                viewModel.clearQueue()
                showQueueSheet = false
            },
            onMoveItem = { fromIndex, toIndex ->
                viewModel.moveQueueItem(fromIndex, toIndex)
            },
        )
    }

    if (showTuningDialog) {
        TempoPitchDialog(
            state = uiState,
            onRateChange = viewModel::setPlaybackRate,
            onPitchChange = viewModel::setPitchSemitones,
            onLinkChange = viewModel::setPitchLinked,
            onReset = viewModel::resetTuningAndPersist,
            onDismiss = { showTuningDialog = false },
        )
    }
}

@Composable
private fun TempoPitchDialog(
    state: PlayerUiState,
    onRateChange: (Float) -> Unit,
    onPitchChange: (Float) -> Unit,
    onLinkChange: (Boolean) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Tempo & Pitch",
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { onLinkChange(!state.isPitchLinked) }) {
                    Icon(
                        imageVector = if (state.isPitchLinked) {
                            Icons.Filled.Link
                        } else {
                            Icons.Filled.LinkOff
                        },
                        contentDescription = if (state.isPitchLinked) {
                            "Unlink tempo and pitch"
                        } else {
                            "Link tempo and pitch"
                        },
                        tint = if (state.isPitchLinked) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }
        },
        text = {
            Column {
                SliderLabel(
                    label = "Speed",
                    value = "${(state.playbackRate * 100).roundToInt()}%",
                    range = "${(MIN_PLAYBACK_RATE * 100).roundToInt()}–${(MAX_PLAYBACK_RATE * 100).roundToInt()}%",
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = {
                            val speedPercent = (state.playbackRate * 100).roundToInt() - 1
                            onRateChange((speedPercent / 100f).coerceIn(MIN_PLAYBACK_RATE, MAX_PLAYBACK_RATE))
                        },
                        enabled = (state.playbackRate * 100).roundToInt() > (MIN_PLAYBACK_RATE * 100).roundToInt(),
                    ) {
                        Icon(Icons.Filled.Remove, contentDescription = "Decrease speed by 1%")
                    }
                    Slider(
                        value = state.playbackRate,
                        onValueChange = onRateChange,
                        valueRange = MIN_PLAYBACK_RATE..MAX_PLAYBACK_RATE,
                        modifier = Modifier.weight(1f),
                        colors = SliderDefaults.colors(
                            thumbColor = MaterialTheme.colorScheme.primary,
                            activeTrackColor = MaterialTheme.colorScheme.primary,
                        ),
                    )
                    IconButton(
                        onClick = {
                            val speedPercent = (state.playbackRate * 100).roundToInt() + 1
                            onRateChange((speedPercent / 100f).coerceIn(MIN_PLAYBACK_RATE, MAX_PLAYBACK_RATE))
                        },
                        enabled = (state.playbackRate * 100).roundToInt() < (MAX_PLAYBACK_RATE * 100).roundToInt(),
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = "Increase speed by 1%")
                    }
                }

                SliderLabel(
                    label = "Pitch",
                    value = pitchLabel(state.pitchSemitones, state.isPitchLinked),
                    range = "-$MAX_PITCH_SEMITONES–+$MAX_PITCH_SEMITONES st",
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { onPitchChange(state.pitchSemitones - 1f) },
                        enabled = state.pitchSemitones > -MAX_PITCH_SEMITONES,
                    ) {
                        Icon(Icons.Filled.Remove, contentDescription = "Decrease pitch by 1 semitone")
                    }
                    Slider(
                        value = state.pitchSemitones,
                        onValueChange = onPitchChange,
                        valueRange = -MAX_PITCH_SEMITONES.toFloat()..MAX_PITCH_SEMITONES.toFloat(),
                        steps = if (state.isPitchLinked) 0 else MAX_PITCH_SEMITONES * 2 - 1,
                        modifier = Modifier.weight(1f),
                        colors = SliderDefaults.colors(
                            thumbColor = MaterialTheme.colorScheme.primary,
                            activeTrackColor = MaterialTheme.colorScheme.primary,
                        ),
                    )
                    IconButton(
                        onClick = { onPitchChange(state.pitchSemitones + 1f) },
                        enabled = state.pitchSemitones < MAX_PITCH_SEMITONES,
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = "Increase pitch by 1 semitone")
                    }
                }

                Text(
                    text = if (state.isPitchLinked) {
                        "Linked — pitch rises and falls with tempo"
                    } else {
                        "Unlinked — pitch and tempo set separately"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Done")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onReset,
                enabled = state.playbackRate != 1.0f || state.pitchSemitones != 0f,
            ) {
                Text("Reset")
            }
        },
    )
}

@Composable
private fun SliderLabel(label: String, value: String, range: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = "$label: $value",
            style = MaterialTheme.typography.labelLarge,
        )
        Text(
            text = range,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun pitchLabel(pitch: Float, linked: Boolean): String {
    if (linked) {
        return if (abs(pitch) < 0.05f) "0.0 st" else "%+.1f st".format(pitch)
    }
    val semitones = pitch.roundToInt()
    return when {
        semitones > 0 -> "+$semitones st"
        semitones < 0 -> "$semitones st"
        else -> "0 st"
    }
}
