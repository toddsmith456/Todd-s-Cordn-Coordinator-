package org.cordn.coordinator.service
import org.junit.Assert.*
import org.junit.Test
class NativeFailureTest {
    @Test fun onlyExplicitTransientFailuresRetry() {
        assertTrue(NativeFailure.parse("""{"kind":"transient","message":"transport exited"}""").transient)
        assertFalse(NativeFailure.parse("""{"kind":"fatal","message":"storage failed"}""").transient)
        assertFalse(NativeFailure.parse("""{"kind":"new-kind","message":"secret"}""").transient)
        assertFalse(NativeFailure.parse("random secret").transient)
        assertFalse(NativeFailure.parse("random secret").message.contains("secret"))
    }
}
