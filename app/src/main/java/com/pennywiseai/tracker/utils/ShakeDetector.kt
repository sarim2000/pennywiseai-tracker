package com.pennywiseai.tracker.utils

enum class MotionTrigger {
    SHAKE,
    THEFT_SNATCH
}

enum class AntiTheftSensitivity {
    STANDARD,
    SENSITIVE;

    companion object {
        fun fromString(value: String?): AntiTheftSensitivity =
            when (value?.uppercase()) {
                "STANDARD" -> STANDARD
                "SENSITIVE" -> SENSITIVE
                else -> SENSITIVE
            }
    }
}

/**
 * Turns raw accelerometer samples (m/s², gravity included, any orientation) into
 * security triggers (theft snatches and shakes):
 *
 * 1. Theft Snatch: A sudden, forceful yank or snatch (high acceleration impulse
 *    lasting >= 80 ms, distinct from an instantaneous <= 60 ms mechanical knock or
 *    setting the phone down on a desk).
 *
 * 2. Shake: Sustained vigorous back-and-forth oscillation where most samples in the
 *    window exceed the hard threshold (inspired by Square's Seismic).
 *
 * Cooldown: After a trigger, waits for a quiet second before another can fire.
 */
class ShakeDetector(
    var sensitivity: AntiTheftSensitivity = AntiTheftSensitivity.STANDARD
) {
    private val window = ArrayDeque<Pair<Long, Boolean>>() // timestamp, hard
    private var hardInWindow = 0
    private var lastTriggerNs = 0L

    // Tracks continuous high-acceleration bursts for snatch detection
    private var snatchBurstStartNs = 0L
    private var snatchBurstCount = 0

    /** True when this sample completes a shake or snatch. */
    fun onSample(x: Float, y: Float, z: Float, timestampNs: Long): Boolean {
        return detect(x, y, z, timestampNs) != null
    }

    /**
     * Inspects the sample and returns [MotionTrigger.THEFT_SNATCH], [MotionTrigger.SHAKE],
     * or null if no trigger condition was met.
     */
    fun detect(x: Float, y: Float, z: Float, timestampNs: Long): MotionTrigger? {
        val magSquared = x * x + y * y + z * z
        val (shakeThreshold, snatchThreshold, minWindowNs, ratioNum, ratioDen) = when (sensitivity) {
            AntiTheftSensitivity.SENSITIVE -> Config(
                shakeThreshold = 11.5f,
                snatchThreshold = 18.0f,
                minWindowNs = 200_000_000L,
                ratioNum = 2,
                ratioDen = 3
            )
            AntiTheftSensitivity.STANDARD -> Config(
                shakeThreshold = 13.0f,
                snatchThreshold = 24.0f,
                minWindowNs = 250_000_000L,
                ratioNum = 3,
                ratioDen = 4
            )
        }

        val hard = magSquared > shakeThreshold * shakeThreshold
        val isSnatchSample = magSquared > snatchThreshold * snatchThreshold

        if (lastTriggerNs != 0L && timestampNs - lastTriggerNs < COOLDOWN_NS) {
            if (hard || isSnatchSample) lastTriggerNs = timestampNs // still moving: wait for it to settle
            return null
        }

        // Snatch detection: sustained high force >= 80 ms (excludes knocks <= 60 ms)
        if (isSnatchSample) {
            if (snatchBurstStartNs == 0L) {
                snatchBurstStartNs = timestampNs
                snatchBurstCount = 1
            } else {
                snatchBurstCount++
                val snatchSpan = timestampNs - snatchBurstStartNs
                if (snatchSpan in MIN_SNATCH_BURST_NS..MAX_SNATCH_BURST_NS && snatchBurstCount >= MIN_SNATCH_SAMPLES) {
                    reset()
                    lastTriggerNs = timestampNs
                    return MotionTrigger.THEFT_SNATCH
                }
            }
        } else {
            snatchBurstStartNs = 0L
            snatchBurstCount = 0
        }

        // Shake detection: sliding window over samples
        window.addLast(timestampNs to hard)
        if (hard) hardInWindow++
        while (timestampNs - window.first().first > WINDOW_NS) {
            if (window.removeFirst().second) hardInWindow--
        }

        val span = timestampNs - window.first().first
        if (span < minWindowNs || hardInWindow < window.size * ratioNum / ratioDen) return null

        reset()
        lastTriggerNs = timestampNs
        return MotionTrigger.SHAKE
    }

    private fun reset() {
        window.clear()
        hardInWindow = 0
        snatchBurstStartNs = 0L
        snatchBurstCount = 0
    }

    private data class Config(
        val shakeThreshold: Float,
        val snatchThreshold: Float,
        val minWindowNs: Long,
        val ratioNum: Int,
        val ratioDen: Int
    )

    private companion object {
        const val WINDOW_NS = 500_000_000L
        const val COOLDOWN_NS = 1_000_000_000L
        const val MIN_SNATCH_BURST_NS = 80_000_000L  // At least 80 ms of continuous high force
        const val MAX_SNATCH_BURST_NS = 400_000_000L // Snatch impulse window
        const val MIN_SNATCH_SAMPLES = 4             // At least 4 consecutive high-force samples
    }
}
