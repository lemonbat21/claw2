package com.clawassistant.capture

import kotlin.math.max
import kotlin.math.min

/**
 * Pure Kotlin Part 7 colour check maths (Section E6).
 * Uses HSV Saturation ONLY — never brightness (V).
 */
object ColorCheckMath {

    /** Computes HSV saturation (0f..1f) from 0xAARRGGBB pixel without touching Android Color class. */
    fun rgbSaturation(argb: Int): Double {
        val r = ((argb ushr 16) and 0xFF) / 255.0
        val g = ((argb ushr 8) and 0xFF) / 255.0
        val b = (argb and 0xFF) / 255.0
        val maxVal = max(r, max(g, b))
        val minVal = min(r, min(g, b))
        if (maxVal <= 1e-6) return 0.0
        return ((maxVal - minVal) / maxVal).coerceIn(0.0, 1.0)
    }

    /** Computes average saturation over a list of ARGB pixels in the NxN patch. */
    fun averageSaturation(argbPixels: IntArray): Double {
        if (argbPixels.isEmpty()) return 0.0
        var sum = 0.0
        for (px in argbPixels) {
            sum += rgbSaturation(px)
        }
        return sum / argbPixels.size.toDouble()
    }

    fun midpointSaturation(greySat: Double, pinkSat: Double): Double = (greySat + pinkSat) / 2.0

    fun parseGreySamples(csv: String): List<Double> =
        csv.split(',').mapNotNull { it.trim().toDoubleOrNull() }.filter { it.isFinite() && it >= 0.0 }

    fun appendGreySample(csv: String, newSec: Double, maxKeep: Int = 20): Pair<String, Double> {
        val list = (parseGreySamples(csv) + newSec).takeLast(maxKeep)
        val sorted = list.sorted()
        val med = if (sorted.size % 2 == 1) sorted[sorted.size / 2]
        else (sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2.0
        val out = list.joinToString(",") { String.format(java.util.Locale.US, "%.3f", it) }
        return out to med
    }
}

/**
 * Tracks consecutive frames with S >= S_mid (Section E6).
 * Resets counter whenever a frame drops below S_mid.
 */
class ReadyColorDetector(
    private val sMid: Double,
    private val requiredFrames: Int
) {
    var consecutiveReadyFrames: Int = 0
        private set

    fun pushSample(saturation: Double): Boolean {
        if (saturation >= sMid) {
            consecutiveReadyFrames++
        } else {
            consecutiveReadyFrames = 0
        }
        return consecutiveReadyFrames >= requiredFrames
    }

    fun reset() {
        consecutiveReadyFrames = 0
    }
}
