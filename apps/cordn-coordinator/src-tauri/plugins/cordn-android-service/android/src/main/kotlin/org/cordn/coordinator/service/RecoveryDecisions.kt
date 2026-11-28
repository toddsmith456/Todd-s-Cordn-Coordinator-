package org.cordn.coordinator.service

/** Pure threshold logic: timestamps use uptime, never client traffic or wall time. */
internal object RecoveryDecisions {
    fun repairDue(now: Long, noRelaySince: Long, repairAt: Long, attempts: Int): Boolean {
        if (noRelaySince == 0L || attempts >= 2) return false
        return now - (if (attempts == 0) noRelaySince else repairAt) >= 120_000L
    }
    fun restartDue(mode: String, now: Long, stalledSince: Long, repairAt: Long, attempts: Int, nextRestart: Long): Boolean {
        if (now < nextRestart) return false
        val stall = stalledSince != 0L && now - stalledSince >= 180_000L
        val relay = mode in setOf("balanced", "aggressive") && attempts >= 2 && repairAt != 0L && now - repairAt >= 120_000L
        return stall || relay
    }
}
