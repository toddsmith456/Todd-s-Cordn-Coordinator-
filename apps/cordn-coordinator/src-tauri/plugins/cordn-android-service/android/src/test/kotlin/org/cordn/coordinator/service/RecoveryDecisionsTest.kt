package org.cordn.coordinator.service
import org.junit.Assert.*
import org.junit.Test
class RecoveryDecisionsTest {
    @Test fun noTrafficAndNoFaultDoNotRestart() {
        assertFalse(RecoveryDecisions.repairDue(900_000, 0, 0, 0))
        for (mode in listOf("conservative", "balanced", "aggressive"))
            assertFalse(RecoveryDecisions.restartDue(mode, 900_000, 0, 0, 0, 0))
    }
    @Test fun relayLossNeedsTwoRepairsAndConservativeDoesNotEscalate() {
        assertFalse(RecoveryDecisions.repairDue(120_000, 1, 0, 0))
        assertTrue(RecoveryDecisions.repairDue(120_001, 1, 0, 0))
        assertFalse(RecoveryDecisions.repairDue(240_000, 1, 120_001, 1))
        assertTrue(RecoveryDecisions.repairDue(240_001, 1, 120_001, 1))
        assertFalse(RecoveryDecisions.repairDue(360_001, 1, 240_001, 2))
        assertFalse(RecoveryDecisions.restartDue("conservative", 360_001, 0, 240_001, 2, 0))
        assertFalse(RecoveryDecisions.restartDue("balanced", 240_001, 0, 120_001, 1, 0))
        assertFalse(RecoveryDecisions.restartDue("balanced", 360_000, 0, 240_001, 2, 0))
        assertTrue(RecoveryDecisions.restartDue("balanced", 360_001, 0, 240_001, 2, 0))
        assertTrue(RecoveryDecisions.restartDue("aggressive", 360_001, 0, 240_001, 2, 0))
    }
    @Test fun sustainedStallAndCooldownAreEnforced() {
        assertFalse(RecoveryDecisions.restartDue("conservative", 180_000, 1, 0, 0, 0))
        assertTrue(RecoveryDecisions.restartDue("conservative", 180_001, 1, 0, 0, 0))
        assertFalse(RecoveryDecisions.restartDue("balanced", 180_001, 1, 0, 0, 180_002))
    }
    @Test fun aggressiveEscalatesSoonerButStillRequiresEvidenceAndRepairs() {
        assertFalse(RecoveryDecisions.restartDue("aggressive", 120_000, 1, 0, 0, 0))
        assertTrue(RecoveryDecisions.restartDue("aggressive", 120_001, 1, 0, 0, 0))
        assertFalse(RecoveryDecisions.restartDue("balanced", 120_001, 1, 0, 0, 0))
        assertFalse(RecoveryDecisions.restartDue("aggressive", 300_000, 0, 240_001, 2, 0))
        assertTrue(RecoveryDecisions.restartDue("aggressive", 300_001, 0, 240_001, 2, 0))
        assertFalse(RecoveryDecisions.restartDue("balanced", 300_001, 0, 240_001, 2, 0))
        assertFalse(RecoveryDecisions.restartDue("aggressive", 300_001, 0, 240_001, 1, 0))
    }
    @Test fun unknownModeFailsConservatively() {
        assertFalse(RecoveryDecisions.restartDue("bad-mode", 360_001, 0, 240_001, 2, 0))
    }
}
