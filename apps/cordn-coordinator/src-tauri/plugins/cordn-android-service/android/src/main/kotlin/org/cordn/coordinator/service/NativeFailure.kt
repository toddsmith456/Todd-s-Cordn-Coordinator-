package org.cordn.coordinator.service

import org.json.JSONObject

/** Treat malformed or unknown errors conservatively: never retry unknown local failures forever. */
internal data class NativeFailure(val transient: Boolean, val message: String) {
    companion object {
        fun parse(raw: String): NativeFailure = try {
            val json = JSONObject(raw)
            when (json.getString("kind")) {
                "transient" -> NativeFailure(true, json.getString("message"))
                "fatal" -> NativeFailure(false, json.getString("message"))
                else -> NativeFailure(false, "Coordinator error; manual attention required")
            }
        } catch (_: Exception) { NativeFailure(false, "Coordinator error; manual attention required") }
    }
}
