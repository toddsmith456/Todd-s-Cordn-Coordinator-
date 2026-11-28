package org.cordn.coordinator.service

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class CoordinationLocksTest {
    @Test fun leaseExcludesConcurrentWorker() {
        val root = Files.createTempDirectory("cordn-lease").toFile()
        try {
            val lease = CoordinationLocks.tryLease(root, "default")
            assertNotNull(lease); assertNull(CoordinationLocks.tryLease(root, "default"))
            val other = CoordinationLocks.tryLease(root, "other"); assertNotNull(other); other!!.close()
            lease!!.close()
            val after = CoordinationLocks.tryLease(root, "default"); assertNotNull(after); after!!.close()
        } finally { root.deleteRecursively() }
    }
    @Test fun controlSerializesWithinProcess() {
        val root = Files.createTempDirectory("cordn-control").toFile()
        val entered = CountDownLatch(1); val release = CountDownLatch(1); val second = CountDownLatch(1)
        val t = Thread { CoordinationLocks.control(root, "default") { entered.countDown(); release.await(5, TimeUnit.SECONDS) } }
        val u = Thread { CoordinationLocks.control(root, "default") { second.countDown() } }
        try {
            t.start(); assertTrue(entered.await(2, TimeUnit.SECONDS)); u.start()
            assertFalse(second.await(100, TimeUnit.MILLISECONDS)); release.countDown()
            assertTrue(second.await(2, TimeUnit.SECONDS)); t.join(); u.join()
        } finally { release.countDown(); root.deleteRecursively() }
    }
    @Test(expected = IllegalArgumentException::class) fun rejectsPathTraversal() {
        val root = Files.createTempDirectory("cordn-invalid").toFile()
        try { CoordinationLocks.tryLease(root, "../escape") } finally { root.deleteRecursively() }
    }
}
