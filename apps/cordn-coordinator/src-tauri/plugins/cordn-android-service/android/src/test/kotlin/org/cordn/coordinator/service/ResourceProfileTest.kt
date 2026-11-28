package org.cordn.coordinator.service
import org.junit.Assert.assertEquals
import org.junit.Test
class ResourceProfileTest {
    @Test fun constrainedPhonesUseFewerWorkers() {
        assertEquals(2, ResourceProfile.runtimeWorkers(2L * 1024 * 1024 * 1024, 8, false))
        assertEquals(1, ResourceProfile.runtimeWorkers(2L * 1024 * 1024 * 1024, 1, false))
        assertEquals(2, ResourceProfile.runtimeWorkers(4L * 1024 * 1024 * 1024, 8, true))
    }
    @Test fun largerOrUnknownMemoryKeepsDefault() {
        assertEquals(0, ResourceProfile.runtimeWorkers(4L * 1024 * 1024 * 1024, 8, false))
        assertEquals(0, ResourceProfile.runtimeWorkers(0, 8, false))
    }
}
