package org.cordn.coordinator.service

import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.util.concurrent.ConcurrentHashMap

/** Lock files must remain outside the directories that can be deleted. */
internal object CoordinationLocks {
    private val local = ConcurrentHashMap<String, Any>()
    private fun file(root: File, id: String, kind: String): File {
        require(id.matches(Regex("[A-Za-z0-9_-]{1,64}"))) { "Invalid coordinator ID" }
        val dir = File(root, ".coordinator-locks")
        check(dir.isDirectory || dir.mkdirs() || dir.isDirectory) { "Could not create lock directory" }
        return File(dir, "$id.$kind.lock")
    }
    private fun <T> withLock(root: File, id: String, kind: String, block: () -> T): T {
        val path = file(root, id, kind)
        val mutex = local.getOrPut(path.absolutePath) { Any() }
        return synchronized(mutex) { RandomAccessFile(path, "rw").use { f -> f.channel.lock().use { block() } } }
    }
    fun <T> control(root: File, id: String, block: () -> T): T = withLock(root, id, "control", block)
    fun <T> journal(root: File, id: String, block: () -> T): T = withLock(root, id, "journal", block)
    // Do not open and close a second descriptor for an already-held POSIX lock:
    // closing another descriptor for the same inode may release process locks.
    private val leases = mutableSetOf<String>()
    class Lease internal constructor(private val file: RandomAccessFile, private val lock: FileLock, private val path: String) : AutoCloseable {
        override fun close() = synchronized(leases) {
            try { lock.release() } finally { try { file.close() } finally { leases.remove(path) } }
        }
    }
    fun tryLease(root: File, id: String): Lease? = synchronized(leases) {
        val path = file(root, id, "worker")
        if (path.absolutePath in leases) return@synchronized null
        val handle = RandomAccessFile(path, "rw")
        try {
            val lock = handle.channel.tryLock()
            if (lock == null) { handle.close(); null }
            else { leases.add(path.absolutePath); Lease(handle, lock, path.absolutePath) }
        } catch (_: OverlappingFileLockException) { handle.close(); null }
        catch (e: Exception) { handle.close(); throw e }
    }
}
