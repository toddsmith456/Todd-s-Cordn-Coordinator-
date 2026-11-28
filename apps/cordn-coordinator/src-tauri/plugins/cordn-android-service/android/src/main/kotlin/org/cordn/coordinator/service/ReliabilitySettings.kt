package org.cordn.coordinator.service

import android.util.AtomicFile
import java.io.File
import org.json.JSONObject

/** Local settings contain no identity, relay, or message data. */
internal object ReliabilitySettings {
    private fun settings(root: File, id: String) = AtomicFile(File(InstanceRegistry.instanceDir(root, id), "reliability.json"))
    private fun desired(root: File, id: String) = AtomicFile(File(InstanceRegistry.instanceDir(root, id), "desired-running.json"))

    fun read(root: File, id: String): JSONObject = try {
        settings(root, id).openRead().bufferedReader().use { JSONObject(it.readText()) }
    } catch (_: java.io.FileNotFoundException) {
        JSONObject().put("mode", "balanced").put("resumeAfterBoot", false)
    }
    fun save(root: File, id: String, mode: String, resume: Boolean) {
        require(mode in setOf("conservative", "balanced", "aggressive")) { "Invalid recovery mode" }
        write(settings(root, id), JSONObject().put("mode", mode).put("resumeAfterBoot", resume))
    }
    private fun desiredState(root: File, id: String): DesiredState = try {
        desired(root, id).openRead().bufferedReader().use { DesiredState.parse(JSONObject(it.readText())) }
    } catch (_: java.io.FileNotFoundException) { DesiredState(false, 0, false) }
    fun wanted(root: File, id: String): Boolean = desiredState(root, id).wanted
    fun generation(root: File, id: String): Long = desiredState(root, id).generation
    fun setWanted(root: File, id: String, value: Boolean) {
        write(desired(root, id), desiredState(root, id).userIntent(value).json())
    }
    fun blockIfGeneration(root: File, id: String, generation: Long) {
        val before = desiredState(root, id)
        val after = before.block(generation)
        if (before != after) write(desired(root, id), after.json())
    }
    private fun write(file: AtomicFile, value: JSONObject) {
        file.baseFile.parentFile?.mkdirs()
        val output = file.startWrite()
        try { output.write(value.toString().toByteArray()); file.finishWrite(output) }
        catch (e: Exception) { file.failWrite(output); throw e }
    }
}
