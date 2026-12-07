package com.clawassistant.profiles

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One user tap measurement row stored for a machine profile (Section E1 / E2 / D3).
 * Uses left/right screen position u only (Rule B.3).
 */
@Entity(
    tableName = "calibration_taps",
    foreignKeys = [
        ForeignKey(
            entity = MachineProfile::class,
            parentColumns = ["id"],
            childColumns = ["profileId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("profileId")]
)
data class CalibrationTapRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val profileId: Long,
    val camera: CameraView,
    val sxSec: Double,
    val nxCount: Int,
    val sySec: Double,
    val nyCount: Int,
    val uPx: Double,
    val txThisRoundSec: Double,
    val tyThisRoundSec: Double,
    val roundId: Long,
    val tapSource: String,
    val timestampMs: Long,
    val dropped: Boolean = false,
    val predictionMissPx: Double? = null,
    val predictionPrizeWidthPx: Double? = null
)

enum class CameraView {
    A,
    B
}
