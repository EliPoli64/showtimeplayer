package com.showtimeplayer.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.showtimeplayer.data.db.entity.TrackTuningEntity

@Dao
interface TrackTuningDao {
    @Query("SELECT * FROM track_tunings WHERE trackId = :trackId")
    suspend fun getForTrack(trackId: Long): TrackTuningEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(tuning: TrackTuningEntity)
}
