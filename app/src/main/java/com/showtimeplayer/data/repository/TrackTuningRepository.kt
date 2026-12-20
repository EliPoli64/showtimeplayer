package com.showtimeplayer.data.repository

import com.showtimeplayer.data.db.dao.TrackTuningDao
import com.showtimeplayer.data.db.entity.TrackTuningEntity

class TrackTuningRepository(
    private val trackTuningDao: TrackTuningDao,
) {
    suspend fun getForTrack(trackId: Long): TrackTuningEntity? =
        trackTuningDao.getForTrack(trackId)

    suspend fun save(tuning: TrackTuningEntity) =
        trackTuningDao.upsert(tuning)
}
