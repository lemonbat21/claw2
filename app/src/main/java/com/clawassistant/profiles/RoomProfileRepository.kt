package com.clawassistant.profiles

import androidx.room.withTransaction
import com.clawassistant.settings.SettingsStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first

/** Room-backed profile repository paired with DataStore active profile selection. */
class RoomProfileRepository(
    private val db: ClawDatabase,
    private val store: SettingsStore
) : ProfileRepository {

    private val dao = db.dao()

    override fun observeProfiles(): Flow<List<MachineProfile>> = dao.observeAll()

    override fun observeActiveProfile(): Flow<MachineProfile?> =
        combine(store.activeProfileId, dao.observeAll()) { activeId, list ->
            list.firstOrNull { it.id == activeId } ?: list.firstOrNull()
        }

    override fun observeTaps(profileId: Long): Flow<List<CalibrationTapRow>> = dao.observeTaps(profileId)

    override suspend fun ensureDefaultProfile() {
        val createdId: Long? = db.withTransaction {
            if (dao.count() == 0) {
                val now = System.currentTimeMillis()
                dao.insert(MachineProfile(name = "Default", createdAt = now, updatedAt = now))
            } else {
                null
            }
        }
        if (createdId != null) {
            store.setActiveProfileId(createdId)
            return
        }
        val all = dao.getAll()
        val activeId = store.activeProfileId.first()
        if (all.isNotEmpty() && all.none { it.id == activeId }) {
            store.setActiveProfileId(all.first().id)
        }
    }

    override suspend fun getProfile(id: Long): MachineProfile? = dao.getById(id)

    override suspend fun getActiveProfile(): MachineProfile? {
        ensureDefaultProfile()
        val activeId = store.activeProfileId.first()
        val all = dao.getAll()
        return all.firstOrNull { it.id == activeId } ?: all.firstOrNull()
    }

    override suspend fun getTaps(profileId: Long): List<CalibrationTapRow> = dao.getTaps(profileId)

    override suspend fun create(name: String): ProfileResult<MachineProfile> {
        val existingNames = dao.getAll().map { it.name }
        ProfileRules.validateName(name, existingNames)?.let { return ProfileResult.Error(it) }
        val now = System.currentTimeMillis()
        val profile = MachineProfile(name = name.trim(), createdAt = now, updatedAt = now)
        val newId = dao.insert(profile)
        return ProfileResult.Ok(profile.copy(id = newId))
    }

    override suspend fun rename(id: Long, name: String): ProfileResult<Unit> {
        val profile = dao.getById(id) ?: return ProfileResult.Error("Profile not found")
        val otherNames = dao.getAll().filter { it.id != id }.map { it.name }
        ProfileRules.validateName(name, otherNames)?.let { return ProfileResult.Error(it) }
        dao.update(profile.copy(name = name.trim(), updatedAt = System.currentTimeMillis()))
        return ProfileResult.Ok(Unit)
    }

    override suspend fun duplicate(id: Long): ProfileResult<MachineProfile> {
        val source = dao.getById(id) ?: return ProfileResult.Error("Profile not found")
        val newName = ProfileRules.uniqueCopyName(source.name, dao.getAll().map { it.name })
        val now = System.currentTimeMillis()
        val copy = source.copy(id = 0, name = newName, createdAt = now, updatedAt = now)
        val insertedId = db.withTransaction {
            val newId = dao.insert(copy)
            dao.insertTaps(dao.getTaps(id).map { it.copy(id = 0, profileId = newId) })
            newId
        }
        return ProfileResult.Ok(copy.copy(id = insertedId))
    }

    override suspend fun update(profile: MachineProfile): ProfileResult<Unit> {
        if (dao.getById(profile.id) == null) return ProfileResult.Error("Profile not found")
        val otherNames = dao.getAll().filter { it.id != profile.id }.map { it.name }
        ProfileRules.validate(profile, otherNames)?.let { return ProfileResult.Error(it) }
        dao.update(profile.copy(name = profile.name.trim(), updatedAt = System.currentTimeMillis()))
        return ProfileResult.Ok(Unit)
    }

    override suspend fun saveAnchor(anchor: ButtonAnchor, point: AnchorPoint): ProfileResult<MachineProfile> {
        val current = getActiveProfile() ?: return ProfileResult.Error("No active profile")
        val updated = current.withAnchor(anchor, point).copy(updatedAt = System.currentTimeMillis())
        ProfileRules.validateNumbers(updated)?.let { return ProfileResult.Error(it) }
        dao.update(updated)
        return ProfileResult.Ok(updated)
    }

    override suspend fun clearAnchors(id: Long): ProfileResult<MachineProfile> {
        val current = dao.getById(id) ?: return ProfileResult.Error("Profile not found")
        val updated = current.clearAllAnchors().copy(updatedAt = System.currentTimeMillis())
        dao.update(updated)
        return ProfileResult.Ok(updated)
    }

    override suspend fun updateCalibration(
        profileId: Long,
        add: List<CalibrationTapRow>,
        removeIds: List<Long>,
        transform: (MachineProfile, List<CalibrationTapRow>) -> MachineProfile
    ): MachineProfile? = db.withTransaction {
        val profile = dao.getById(profileId) ?: return@withTransaction null
        if (removeIds.isNotEmpty()) dao.deleteTaps(profileId, removeIds)
        if (add.isNotEmpty()) dao.insertTaps(add)
        val updated = transform(profile, dao.getTaps(profileId)).copy(updatedAt = System.currentTimeMillis())
        dao.update(updated)
        updated
    }

    override suspend fun clearCalibration(profileId: Long): ProfileResult<MachineProfile> {
        val cleared = db.withTransaction {
            val current = dao.getById(profileId) ?: return@withTransaction null
            dao.clearTaps(profileId)
            val updated = current.withoutFit().copy(
                updatedAt = System.currentTimeMillis(),
                tmaxXSec = null,
                tmaxYSec = null,
                prizeWidthPx = null,
                prizeTapAx = null,
                prizeTapAy = null,
                prizeTapBx = null,
                prizeTapBy = null,
                lastTapYaPx = null,
                lastTapYbPx = null,
                coverageMask = 0
            )
            dao.update(updated)
            updated
        }
        return cleared?.let { ProfileResult.Ok(it) } ?: ProfileResult.Error("Profile not found")
    }

    override suspend fun delete(id: Long): ProfileResult<Unit> {
        val all = dao.getAll()
        if (all.none { it.id == id }) return ProfileResult.Error("Profile not found")
        if (!ProfileRules.canDelete(all.size)) {
            return ProfileResult.Error("The last profile can't be deleted")
        }
        dao.deleteById(id)
        if (store.activeProfileId.first() == id) {
            ProfileRules.nextActiveAfterDelete(all, id)?.let { store.setActiveProfileId(it) }
        }
        return ProfileResult.Ok(Unit)
    }

    override suspend fun setActive(id: Long) {
        if (dao.getById(id) != null) store.setActiveProfileId(id)
    }
}
