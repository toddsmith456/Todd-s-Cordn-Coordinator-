package org.cordn.coordinator.service

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DesiredStateTest {
    @Test fun upgradesLegacyStateWithoutChangingIntent() {
        val old = DesiredState.parse(JSONObject().put("running", true))
        assertTrue(old.wanted); assertEquals(0L, old.generation)
        assertEquals(old, DesiredState.parse(old.json()))
    }
    @Test fun oldFailureCannotBlockLaterStartOrStop() {
        val start = DesiredState(false, 0, false).userIntent(true)
        val stop = start.userIntent(false)
        assertFalse(stop.block(start.generation).wanted)
        val laterStart = stop.userIntent(true)
        assertTrue(laterStart.block(start.generation).wanted)
        val blocked = laterStart.block(laterStart.generation)
        assertFalse(blocked.wanted)
        assertTrue(blocked.userIntent(true).wanted)
    }
    @Test fun stopAlwaysClearsBlockAndIntent() {
        val blocked = DesiredState(true, 3, true)
        val stopped = blocked.userIntent(false)
        assertFalse(stopped.wanted); assertFalse(stopped.blocked); assertEquals(4L, stopped.generation)
    }
}
