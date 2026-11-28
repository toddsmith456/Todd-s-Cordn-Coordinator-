package org.cordn.coordinator.service

import org.json.JSONObject

/** Transition logic only; callers must hold the per-instance cross-process control lock. */
internal data class DesiredState(val running: Boolean, val generation: Long, val blocked: Boolean) {
    val wanted: Boolean get() = running && !blocked
    fun userIntent(run: Boolean) = DesiredState(run, Math.addExact(generation, 1), false)
    fun block(expectedGeneration: Long): DesiredState =
        if (running && generation == expectedGeneration) copy(blocked = true) else this
    fun json(): JSONObject = JSONObject().put("running", running).put("generation", generation).put("blocked", blocked)
    companion object {
        fun parse(json: JSONObject) = DesiredState(json.getBoolean("running"), json.optLong("generation", 0), json.optBoolean("blocked", false))
    }
}
