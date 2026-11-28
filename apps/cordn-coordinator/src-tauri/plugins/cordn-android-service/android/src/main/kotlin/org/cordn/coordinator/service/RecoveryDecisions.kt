package org.cordn.coordinator.service

/** Pure threshold logic: timestamps use uptime, never client traffic or wall time. */
internal object RecoveryDecisions {
    fun repairDue(now: Long, noRelaySince: Long, repairAt: Long, attempts: Int): Boolean {
        if (noRelaySince == 0L || attempts >= 2) return false
        return now - (if (attempts == 0) noRelaySince else repairAt) >= 120_000L
    }
    fun restartDue(mode: String, now: Long, stalledSince: Long, repairAt: Long, attempts: Int, nextRestart: Long): Boolean {
        if (now < nextRestart) return false
        // Aggressive still requires the same evidence and two repair attempts,
        // but escalates sooner. Unknown settings fall back to conservative timing.
        val aggressive = mode == "aggressive"
        val stall = stalledSince != 0L && now - stalledSince >= if (aggressive) 120_000L else 180_000L
        val relay = mode in setOf("balanced", "aggressive") && attempts >= 2 && repairAt != 0L && now - repairAt >= if (aggressive) 60_000L else 120_000L
        return stall || relay
    }
}
