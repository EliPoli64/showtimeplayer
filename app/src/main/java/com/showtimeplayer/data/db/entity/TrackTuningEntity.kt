package com.showtimeplayer.data.db.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PrimaryKey

@Entity(
    tableName = "track_tunings",
    foreignKeys = [
        ForeignKey(
            entity = TrackEntity::class,
            parentColumns = ["id"],
            childColumns = ["trackId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class TrackTuningEntity(
    @PrimaryKey val trackId: Long,
    val playbackRate: Float,
    val pitchSemitones: Float,
    val isPitchLinked: Boolean,
)
