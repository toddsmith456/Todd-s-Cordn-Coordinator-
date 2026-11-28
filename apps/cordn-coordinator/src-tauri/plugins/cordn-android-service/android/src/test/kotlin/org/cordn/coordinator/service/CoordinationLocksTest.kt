package org.cordn.coordinator.service

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.io.File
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
    @Test fun leaseBlocksAnotherProcessEvenAfterFailedLocalAttempt() {
        val root = Files.createTempDirectory("cordn-cross-process").toFile()
        val probe = """
            import fcntl, sys
            f = open(sys.argv[1], 'r+')
            try:
                fcntl.lockf(f, fcntl.LOCK_EX | fcntl.LOCK_NB)
            except BlockingIOError:
                sys.exit(73)
        """.trimIndent()
        fun attempt(): Int {
            val process = ProcessBuilder("python3", "-c", probe, File(root, ".coordinator-locks/default.worker.lock").absolutePath)
                .redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            val result = process.waitFor()
            check(result == 0 || result == 73) { "lock probe failed ($result): $output" }
            return result
        }
        try {
            val lease = CoordinationLocks.tryLease(root, "default")!!
            assertNull(CoordinationLocks.tryLease(root, "default"))
            assertEquals(73, attempt())
            lease.close()
            assertEquals(0, attempt())
        } finally { root.deleteRecursively() }
    }
}
