package org.cordn.coordinator.service

import android.app.AlarmManager
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class AlarmIsolationTest {
    @Test fun hashCollisionsAndReschedulingKeepOtherInstancesAlarms() {
        val ctx = RuntimeEnvironment.getApplication()
        val root = ctx.noBackupFilesDir
        root.deleteRecursively(); root.mkdirs()
        val manager = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val ids = listOf("Aa", "BB") // Equal Java hash codes in the legacy request-code scheme.
        assertEquals(ids[0].hashCode(), ids[1].hashCode())
        val registry = JSONArray()
        ids.forEach { id -> InstanceRegistry.instanceDir(root, id).mkdirs(); registry.put(JSONObject().put("id", id).put("name", id)) }
        InstanceRegistry.write(root, registry)
        RestartSchedule.save(ctx, ids[0], true, listOf("03:00"), true)
        RestartSchedule.save(ctx, ids[1], true, listOf("04:00"), true)
        fun alarmIds() = shadowOf(manager).scheduledAlarms.map { shadowOf(it.operation).savedIntent.getStringExtra(CordnService.EXTRA_INSTANCE_ID) }.toSet()
        assertEquals(ids.toSet(), alarmIds())
        RestartSchedule.schedule(ctx, ids[0])
        assertEquals(ids.toSet(), alarmIds())
        RestartSchedule.save(ctx, ids[0], false, listOf("03:00"), true)
        assertEquals(setOf(ids[1]), alarmIds())
    }
}
