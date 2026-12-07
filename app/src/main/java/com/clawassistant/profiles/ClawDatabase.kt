package com.clawassistant.profiles

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

class V2Converters {
    @TypeConverter
    fun cameraToString(view: CameraView): String = view.name

    @TypeConverter
    fun stringToCamera(raw: String): CameraView = CameraView.valueOf(raw)
}

/** Local V2 Room database. Only the profiles module talks directly to it. */
@Database(
    entities = [MachineProfile::class, CalibrationTapRow::class],
    version = 11,
    exportSchema = false
)
@TypeConverters(V2Converters::class)
abstract class ClawDatabase : RoomDatabase() {
    abstract fun dao(): ProfileDao

    companion object {
        @Volatile
        private var instance: ClawDatabase? = null

        fun get(context: Context): ClawDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    ClawDatabase::class.java,
                    "claw.db"
                )
                    .addMigrations(MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11)
                    .fallbackToDestructiveMigration()
                    .build()
                    .also { instance = it }
            }

        private val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE profiles ADD COLUMN modelProvisional INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE profiles ADD COLUMN prior_roundId INTEGER")
                db.execSQL("ALTER TABLE profiles ADD COLUMN prior_modelProvisional INTEGER")
                for (column in listOf("hA", "a", "b", "pA", "qA", "hB", "d", "e", "pB", "qB", "wobbleSigmaPx")) {
                    db.execSQL("ALTER TABLE profiles ADD COLUMN prior_$column REAL")
                }
            }
        }

        private val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE calibration_taps ADD COLUMN predictionMissPx REAL")
                db.execSQL("ALTER TABLE calibration_taps ADD COLUMN predictionPrizeWidthPx REAL")
                db.execSQL("ALTER TABLE profiles ADD COLUMN clawWidthCamBPx REAL")
            }
        }

        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE profiles ADD COLUMN singleButtonMode INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE profiles ADD COLUMN greySamplesCsv TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE profiles ADD COLUMN prizeTapAx REAL")
                db.execSQL("ALTER TABLE profiles ADD COLUMN prizeTapAy REAL")
                db.execSQL("ALTER TABLE profiles ADD COLUMN prizeTapBx REAL")
                db.execSQL("ALTER TABLE profiles ADD COLUMN prizeTapBy REAL")
                db.execSQL("ALTER TABLE profiles ADD COLUMN lastTapYaPx REAL")
                db.execSQL("ALTER TABLE profiles ADD COLUMN lastTapYbPx REAL")
                db.execSQL("ALTER TABLE profiles ADD COLUMN coverageMask INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE profiles ADD COLUMN roundTimerSec REAL NOT NULL DEFAULT 30.0")
                db.execSQL("ALTER TABLE profiles ADD COLUMN calibrationScore REAL")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS calibration_taps (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        profileId INTEGER NOT NULL,
                        camera TEXT NOT NULL,
                        sxSec REAL NOT NULL,
                        nxCount INTEGER NOT NULL,
                        sySec REAL NOT NULL,
                        nyCount INTEGER NOT NULL,
                        uPx REAL NOT NULL,
                        txThisRoundSec REAL NOT NULL,
                        tyThisRoundSec REAL NOT NULL,
                        roundId INTEGER NOT NULL,
                        tapSource TEXT NOT NULL,
                        timestampMs INTEGER NOT NULL,
                        dropped INTEGER NOT NULL DEFAULT 0,
                        FOREIGN KEY(profileId) REFERENCES profiles(id) ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_calibration_taps_profileId ON calibration_taps(profileId)")
            }
        }

        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE profiles ADD COLUMN pressTestHoldSec REAL NOT NULL DEFAULT 1.0")
            }
        }

        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DROP TABLE IF EXISTS calibration_runs")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS profiles_v2 (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        name TEXT NOT NULL,
                        createdAt INTEGER NOT NULL,
                        updatedAt INTEGER NOT NULL,
                        notes TEXT NOT NULL,
                        playX REAL,
                        playY REAL,
                        leftX REAL,
                        leftY REAL,
                        rightX REAL,
                        rightY REAL,
                        forwardX REAL,
                        forwardY REAL,
                        backX REAL,
                        backY REAL,
                        dropX REAL,
                        dropY REAL,
                        cameraSwitchX REAL,
                        cameraSwitchY REAL,
                        calPressLengthsSec TEXT NOT NULL DEFAULT '0.6, 1.2, 1.8',
                        warmUpPressSec REAL NOT NULL DEFAULT 1.0,
                        wobbleTestPressSec REAL NOT NULL DEFAULT 0.6,
                        wobbleTestCount INTEGER NOT NULL DEFAULT 3,
                        waitBeforeTapSec REAL NOT NULL DEFAULT 2.5,
                        cameraSwitchWaitSec REAL NOT NULL DEFAULT 1.0,
                        settleBeforeDropSec REAL NOT NULL DEFAULT 1.0,
                        axisGapSec REAL NOT NULL DEFAULT 0.2,
                        travelBudgetPercent REAL NOT NULL DEFAULT 85.0,
                        colorPatchSizePx INTEGER NOT NULL DEFAULT 9,
                        colorReadyFrames INTEGER NOT NULL DEFAULT 3,
                        colorSampleFps INTEGER NOT NULL DEFAULT 20,
                        camerasTooAlikeLimit REAL NOT NULL DEFAULT 0.15,
                        tauAgreementLimitSec REAL NOT NULL DEFAULT 0.15,
                        outlierMedianMultiplier REAL NOT NULL DEFAULT 3.0,
                        scoreWindowSize INTEGER NOT NULL DEFAULT 8,
                        outsideRangeMinMultiplier REAL NOT NULL DEFAULT 0.7,
                        outsideRangeMaxMultiplier REAL NOT NULL DEFAULT 1.3,
                        dotLagSec REAL NOT NULL DEFAULT 0.0,
                        pressAccuracyTargetMs INTEGER NOT NULL DEFAULT 40,
                        pressTestHoldSec REAL NOT NULL DEFAULT 1.0,
                        humanStopReactionSec REAL NOT NULL DEFAULT 0.3,
                        minTrimHoldSec REAL NOT NULL DEFAULT 0.05,
                        greyTimeoutMarginSec REAL NOT NULL DEFAULT 1.0,
                        tmaxXSec REAL,
                        tmaxYSec REAL,
                        hA REAL,
                        a REAL,
                        b REAL,
                        pA REAL,
                        qA REAL,
                        hB REAL,
                        d REAL,
                        e REAL,
                        pB REAL,
                        qB REAL,
                        wobbleSigmaPx REAL,
                        clawWidthPx REAL,
                        clawTapFeature TEXT NOT NULL DEFAULT 'Cable',
                        greyPatchSat REAL,
                        pinkPatchSat REAL,
                        usualGreyTimeSec REAL,
                        prizeWidthPx REAL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT INTO profiles_v2 (id, name, createdAt, updatedAt, notes)
                    SELECT id, name, createdAt, updatedAt, COALESCE(notes, '') FROM profiles
                    """.trimIndent()
                )
                db.execSQL("DROP TABLE profiles")
                db.execSQL("ALTER TABLE profiles_v2 RENAME TO profiles")
            }
        }
    }
}
