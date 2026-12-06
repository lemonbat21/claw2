package com.clawassistant.profiles

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/** Room queries for V2 machine profiles and calibration tap rows. */
@Dao
interface ProfileDao {
    @Query("SELECT * FROM profiles ORDER BY createdAt ASC, id ASC")
    fun observeAll(): Flow<List<MachineProfile>>

    @Query("SELECT * FROM profiles ORDER BY createdAt ASC, id ASC")
    suspend fun getAll(): List<MachineProfile>

    @Query("SELECT * FROM profiles WHERE id = :id")
    suspend fun getById(id: Long): MachineProfile?

    @Query("SELECT COUNT(*) FROM profiles")
    suspend fun count(): Int

    @Insert
    suspend fun insert(profile: MachineProfile): Long

    @Update
    suspend fun update(profile: MachineProfile)

    @Query("DELETE FROM profiles WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Insert
    suspend fun insertTap(row: CalibrationTapRow): Long

    @Query("SELECT * FROM calibration_taps WHERE profileId = :profileId ORDER BY timestampMs ASC, id ASC")
    fun observeTaps(profileId: Long): Flow<List<CalibrationTapRow>>

    @Query("SELECT * FROM calibration_taps WHERE profileId = :profileId ORDER BY timestampMs ASC, id ASC")
    suspend fun getTaps(profileId: Long): List<CalibrationTapRow>

    @Query("UPDATE calibration_taps SET dropped = :dropped WHERE id = :tapId")
    suspend fun setTapDropped(tapId: Long, dropped: Boolean)

    @Query("DELETE FROM calibration_taps WHERE id = :tapId")
    suspend fun deleteTap(tapId: Long)

    @Query("DELETE FROM calibration_taps WHERE profileId = :profileId")
    suspend fun clearTaps(profileId: Long)
}
