package org.cordn.coordinator.service

import java.io.File
import java.io.RandomAccessFile

/** Local bounded journal accepts only fixed categories, never identifiers or messages. */
internal object RecoveryJournal {
    private val categories = setOf("start", "stop", "restart", "retry", "startup-error", "blocked", "network-repair")
    fun record(dir: File, category: String) {
        require(category in categories)
        runCatching {
            dir.mkdirs()
            RandomAccessFile(File(dir, "recovery-events.log"), "rw").use {
                if (it.length() >= 64 * 1024) it.setLength(0)
                it.seek(it.length()); it.write("${System.currentTimeMillis()} $category\n".toByteArray(Charsets.UTF_8))
            }
        }
    }
}
