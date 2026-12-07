package com.clawassistant.profiles

import kotlinx.coroutines.flow.Flow

/** Saving, loading and managing V2 machine profiles and calibration tap rows. */
interface ProfileRepository {
    fun observeProfiles(): Flow<List<MachineProfile>>
    fun observeActiveProfile(): Flow<MachineProfile?>
    fun observeTaps(profileId: Long): Flow<List<CalibrationTapRow>>

    suspend fun ensureDefaultProfile()

    suspend fun getProfile(id: Long): MachineProfile?
    suspend fun getActiveProfile(): MachineProfile?
    suspend fun getTaps(profileId: Long): List<CalibrationTapRow>

    suspend fun create(name: String): ProfileResult<MachineProfile>
    suspend fun rename(id: Long, name: String): ProfileResult<Unit>
    suspend fun duplicate(id: Long): ProfileResult<MachineProfile>
    suspend fun update(profile: MachineProfile): ProfileResult<Unit>
    suspend fun saveAnchor(anchor: ButtonAnchor, point: AnchorPoint): ProfileResult<MachineProfile>
    suspend fun clearAnchors(id: Long): ProfileResult<MachineProfile>
    suspend fun updateCalibration(
        profileId: Long,
        add: List<CalibrationTapRow>,
        removeIds: List<Long>,
        transform: (MachineProfile, List<CalibrationTapRow>) -> MachineProfile
    ): MachineProfile?
    suspend fun clearCalibration(profileId: Long): ProfileResult<MachineProfile>
    suspend fun delete(id: Long): ProfileResult<Unit>
    suspend fun setActive(id: Long)
}
