package com.velavpn.client.core.vpn

/**
 * Pure, testable state machine that detects silent tunnel stalls where uplink bytes
 * advance while downlink stays completely flat (0 bytes) during active interactive usage.
 *
 * Includes anti-flapping cooldown ladder (30s -> 60s -> 180s) and caps recoveries
 * at 3 per 10-minute rolling window.
 */
class StallDetector(
    private val stallWindowMs: Long = DEFAULT_STALL_WINDOW_MS,
    private val minUplinkDeltaBytes: Long = DEFAULT_MIN_UPLINK_DELTA_BYTES,
    private val retryProbeDelayMs: Long = DEFAULT_RETRY_PROBE_DELAY_MS,
    private val requiredConsecutiveFailures: Int = DEFAULT_REQUIRED_FAILURES,
    private val cooldownLadderMs: List<Long> = DEFAULT_COOLDOWN_LADDER_MS,
    private val maxRecoveriesPerWindow: Int = DEFAULT_MAX_RECOVERIES_PER_WINDOW,
    private val recoveryWindowMs: Long = DEFAULT_RECOVERY_WINDOW_MS,
) {
    enum class StallAction {
        NONE,
        RUN_PROBE,
        SCHEDULE_RETRY_PROBE,
        RECOVER_STALL,
    }

    private var windowInitialized: Boolean = false
    private var windowStartMs: Long = 0L
    private var windowStartUp: Long = 0L
    private var windowStartDown: Long = 0L
    private var probeInProgress: Boolean = false
    private var consecutiveProbeFailures: Int = 0
    private var cooldownUntilMs: Long = 0L
    private var escalationLevel: Int = 0
    private val recoveryTimestamps = ArrayDeque<Long>()

    fun reset() {
        windowInitialized = false
        windowStartMs = 0L
        windowStartUp = 0L
        windowStartDown = 0L
        probeInProgress = false
        consecutiveProbeFailures = 0
        cooldownUntilMs = 0L
        escalationLevel = 0
        recoveryTimestamps.clear()
    }

    fun recommendedRetryDelayMs(): Long = retryProbeDelayMs

    fun currentCooldownRemainingMs(nowMs: Long): Long =
        (cooldownUntilMs - nowMs).coerceAtLeast(0L)

    fun onTrafficSample(
        nowMs: Long,
        enabled: Boolean,
        isConnected: Boolean,
        isKillSwitchBlocking: Boolean,
        isScreenInteractive: Boolean,
        uplinkBytes: Long,
        downlinkBytes: Long,
    ): StallAction {
        if (!enabled || !isConnected || isKillSwitchBlocking || !isScreenInteractive) {
            windowInitialized = false
            probeInProgress = false
            consecutiveProbeFailures = 0
            return StallAction.NONE
        }
        pruneOldRecoveries(nowMs)

        if (!windowInitialized || uplinkBytes < windowStartUp || downlinkBytes < windowStartDown) {
            resetWindow(nowMs, uplinkBytes, downlinkBytes)
            return StallAction.NONE
        }

        if (probeInProgress || nowMs < cooldownUntilMs) {
            return StallAction.NONE
        }

        if (recoveryTimestamps.size >= maxRecoveriesPerWindow) {
            return StallAction.NONE
        }

        val elapsed = nowMs - windowStartMs
        if (elapsed < stallWindowMs) {
            return StallAction.NONE
        }

        val deltaUp = uplinkBytes - windowStartUp
        val deltaDown = downlinkBytes - windowStartDown

        if (deltaUp >= minUplinkDeltaBytes && deltaDown == 0L) {
            probeInProgress = true
            return StallAction.RUN_PROBE
        }

        resetWindow(nowMs, uplinkBytes, downlinkBytes)
        return StallAction.NONE
    }

    fun recordProbeResult(
        nowMs: Long,
        probeSucceeded: Boolean,
        uplinkBytes: Long = windowStartUp,
        downlinkBytes: Long = windowStartDown,
    ): StallAction {
        pruneOldRecoveries(nowMs)
        if (probeSucceeded) {
            probeInProgress = false
            consecutiveProbeFailures = 0
            resetWindow(nowMs, uplinkBytes, downlinkBytes)
            return StallAction.NONE
        }

        consecutiveProbeFailures++
        if (consecutiveProbeFailures < requiredConsecutiveFailures) {
            return StallAction.SCHEDULE_RETRY_PROBE
        }

        probeInProgress = false
        consecutiveProbeFailures = 0
        if (recoveryTimestamps.size >= maxRecoveriesPerWindow) {
            resetWindow(nowMs, uplinkBytes, downlinkBytes)
            return StallAction.NONE
        }

        recoveryTimestamps.addLast(nowMs)
        val cooldownMs = cooldownLadderMs.getOrElse(escalationLevel) { cooldownLadderMs.last() }
        cooldownUntilMs = nowMs + cooldownMs
        escalationLevel = (escalationLevel + 1).coerceAtMost((cooldownLadderMs.size - 1).coerceAtLeast(0))
        resetWindow(nowMs, uplinkBytes, downlinkBytes)
        return StallAction.RECOVER_STALL
    }

    private fun resetWindow(nowMs: Long, uplinkBytes: Long, downlinkBytes: Long) {
        windowInitialized = true
        windowStartMs = nowMs
        windowStartUp = uplinkBytes.coerceAtLeast(0L)
        windowStartDown = downlinkBytes.coerceAtLeast(0L)
    }

    private fun pruneOldRecoveries(nowMs: Long) {
        val cutoff = nowMs - recoveryWindowMs
        while (recoveryTimestamps.isNotEmpty() && recoveryTimestamps.first() < cutoff) {
            recoveryTimestamps.removeFirst()
        }
        if (recoveryTimestamps.isEmpty()) {
            escalationLevel = 0
        }
    }

    companion object {
        const val DEFAULT_STALL_WINDOW_MS = 16_000L
        const val DEFAULT_MIN_UPLINK_DELTA_BYTES = 2_048L
        const val DEFAULT_RETRY_PROBE_DELAY_MS = 5_000L
        const val DEFAULT_REQUIRED_FAILURES = 2
        val DEFAULT_COOLDOWN_LADDER_MS = listOf(30_000L, 60_000L, 180_000L)
        const val DEFAULT_MAX_RECOVERIES_PER_WINDOW = 3
        const val DEFAULT_RECOVERY_WINDOW_MS = 10L * 60_000L
    }
}
