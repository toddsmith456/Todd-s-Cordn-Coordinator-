package org.cordn.coordinator.service

/** Cap executor threads for memory-constrained devices on either supported ABI. */
internal object ResourceProfile {
    fun runtimeWorkers(totalBytes: Long, cores: Int, lowRam: Boolean): Int =
        if (totalBytes > 0 && cores > 0 && (lowRam || totalBytes <= 3L * 1024 * 1024 * 1024)) 2 else 0
}
