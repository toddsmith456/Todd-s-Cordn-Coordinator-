package org.cordn.coordinator.service

/** Pure threshold logic: timestamps use uptime, never client traffic or wall time. */
internal object RecoveryDecisions {
    fun repairDue(now: Long, noRelaySince: Long, repairAt: Long): Boolean =
        noRelaySince != 0L && repairAt == 0L && now - noRelaySince >= 120_000L

    fun restartDue(mode: String, now: Long, stalledSince: Long, repairAt: Long, nextRestart: Long): Boolean {
        if (now < nextRestart) return false
        val stall = stalledSince != 0L && now - stalledSince >= 180_000L
        val relay = mode in setOf("balanced", "aggressive") && repairAt != 0L && now - repairAt >= 120_000L
        return stall || relay
    }
}
