package org.cordn.coordinator.service

import android.util.AtomicFile
import java.io.File

/** Local bounded journal accepts only fixed categories, never identifiers or messages. */
internal object RecoveryJournal {
    private val categories = setOf("start", "stop", "restart", "retry", "startup-error", "blocked", "network-repair")
    fun record(dir: File, category: String) {
        require(category in categories)
        runCatching { withJournalLock(dir) {
            dir.mkdirs()
            val base = File(dir, "recovery-events.log")
            val file = AtomicFile(base)
            val previous = if (base.length() <= 64 * 1024) {
                try { file.openRead().bufferedReader().use { it.readLines().takeLast(99) } }
                catch (_: java.io.FileNotFoundException) { emptyList() }
            } else emptyList()
            val output = file.startWrite()
            try {
                val content = (previous + "${System.currentTimeMillis()} $category").joinToString("\n", postfix = "\n")
                output.write(content.toByteArray(Charsets.UTF_8)); file.finishWrite(output)
            } catch (e: Exception) { file.failWrite(output); throw e }
        } }
    }
    fun clear(dir: File) = withJournalLock(dir) {
        val base = File(dir, "recovery-events.log")
        AtomicFile(base).delete()
        check(!base.exists() && !File(base.path + ".bak").exists() && !File(base.path + ".new").exists()) { "Could not clear recovery events" }
    }
    private fun <T> withJournalLock(dir: File, block: () -> T): T {
        val root = dir.parentFile?.parentFile ?: throw IllegalArgumentException("Invalid instance directory")
        return CoordinationLocks.journal(root, dir.name, block)
    }
}
