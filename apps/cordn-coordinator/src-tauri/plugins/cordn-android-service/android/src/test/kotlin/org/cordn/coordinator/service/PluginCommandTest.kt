package org.cordn.coordinator.service

import android.app.Activity
import app.tauri.plugin.Invoke
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import java.io.File
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31])
internal class PluginCommandTest {
    private lateinit var activity: Activity
    private lateinit var plugin: CordnServicePlugin
    private lateinit var root: File
    private val mapper: ObjectMapper = ObjectMapper()
        .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
    private class Invocation { var resolved: JSONObject? = null; var rejected: String? = null }
    private fun invokeJson(args: String, block: (Invoke) -> Unit): Invocation {
        val out = Invocation()
        val invoke = Invoke(1L, "test", 0L, 1L, { which, data ->
            if (which == 0L) out.resolved = JSONObject(data) else out.rejected = JSONObject(data).optString("message")
        }, args, mapper)
        block(invoke)
        return out
    }
    private fun createInstance(name: String): String {
        val r = invokeJson("""{"name":"$name"}""") { plugin.createInstance(it) }
        assertNull(r.rejected, r.rejected); return r.resolved!!.getString("id")
    }
    private fun statusOf(id: String): JSONObject {
        val r = invokeJson("""{"instanceId":"$id"}""") { plugin.statusInstance(it) }
        assertNull(r.rejected, r.rejected); return r.resolved!!
    }
    @Before fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        plugin = CordnServicePlugin(activity); root = activity.noBackupFilesDir
        root.deleteRecursively(); root.mkdirs(); ShadowAlarmManager.setCanScheduleExactAlarms(true)
    }
    @After fun tearDown() { ShadowAlarmManager.setCanScheduleExactAlarms(true); root.deleteRecursively() }

    @Test fun restartScheduleInstancePersistsNestedPayload() {
        val args = """{"instanceId":"default","payload":{"operation":"save","enabled":true,"times":["05:30","17:45"],"hourly":false}}"""
        val jackson = mapper.readValue(args, InstanceScheduleArgs::class.java)
        assertEquals("nested payload binds to {} under plugin mapper", 0, jackson.payload.length())
        val save = invokeJson(args) { plugin.restartScheduleInstance(it) }
        assertNull(save.rejected, save.rejected); assertTrue(save.resolved!!.getBoolean("enabled"))
        val get = invokeJson("""{"instanceId":"default","payload":{"operation":"get"}}""") { plugin.restartScheduleInstance(it) }
        assertNull(get.rejected, get.rejected); val got = get.resolved!!
        assertTrue(got.getBoolean("enabled")); val times = got.getJSONArray("times")
        assertEquals(listOf("05:30", "17:45"), (0 until times.length()).map { times.getString(it) })
        assertFalse(got.optBoolean("hourly"))
    }
    @Test fun savePolicyIsIndependentPerInstance() {
        val a = createInstance("Alpha"); val b = createInstance("Beta")
        val saveA = invokeJson("""{"instanceId":"$a","payload":{"operation":"savePolicy","recoveryMode":"aggressive","resumeAfterBoot":true}}""") { plugin.restartScheduleInstance(it) }
        assertNull(saveA.rejected, saveA.rejected)
        val saveB = invokeJson("""{"instanceId":"$b","payload":{"operation":"savePolicy","recoveryMode":"conservative","resumeAfterBoot":false}}""") { plugin.restartScheduleInstance(it) }
        assertNull(saveB.rejected, saveB.rejected)
        val gotA = invokeJson("""{"instanceId":"$a","payload":{"operation":"get"}}""") { plugin.restartScheduleInstance(it) }
        assertNull(gotA.rejected, gotA.rejected); assertEquals("aggressive", gotA.resolved!!.getString("recoveryMode")); assertTrue(gotA.resolved!!.getBoolean("resumeAfterBoot"))
        val gotB = invokeJson("""{"instanceId":"$b","payload":{"operation":"get"}}""") { plugin.restartScheduleInstance(it) }
        assertNull(gotB.rejected, gotB.rejected); assertEquals("conservative", gotB.resolved!!.getString("recoveryMode")); assertFalse(gotB.resolved!!.getBoolean("resumeAfterBoot"))
    }
    @Test fun wantedRunningCoordinatorIsStoppableAndDeletable() {
        val id = createInstance("Worker")
        val start = invokeJson("""{"instanceId":"$id","configJson":"{\"relayUrls\":[\"wss://relay.example\"],\"serverName\":\"s\",\"serverAbout\":null,\"serverWebsite\":null,\"isAnnounced\":false,\"maxAgeDays\":30}","privateKeyHex":null}""") { plugin.startInstance(it) }
        assertNull(start.rejected, start.rejected); assertTrue(statusOf(id).getBoolean("wanted"))
        File(InstanceRegistry.instanceDir(root, id), "cordn-status.json").writeText(JSONObject().put("state", "running").toString())
        val workerLease = CoordinationLocks.tryLease(root, id); assertNotNull(workerLease)
        val running = statusOf(id); assertEquals("running", running.getString("state")); assertTrue(running.getBoolean("wanted"))
        val blocked = invokeJson("""{"instanceId":"$id"}""") { plugin.deleteInstance(it) }
        assertNotNull(blocked.rejected); assertTrue(blocked.rejected!!.contains("Stop the coordinator and wait"))
        val stop = invokeJson("""{"instanceId":"$id"}""") { plugin.stopInstance(it) }
        assertNull(stop.rejected, stop.rejected); assertEquals("stopping", stop.resolved!!.getString("state")); assertFalse(statusOf(id).getBoolean("wanted"))
        val stillBlocked = invokeJson("""{"instanceId":"$id"}""") { plugin.deleteInstance(it) }; assertNotNull(stillBlocked.rejected)
        workerLease!!.close()
        val delete = invokeJson("""{"instanceId":"$id"}""") { plugin.deleteInstance(it) }; assertNull(delete.rejected, delete.rejected)
    }
    @Test fun identityImportIsRejectedWhenInstanceHasCoordinatorData() {
        val id = createInstance("Has data")
        val db = File(InstanceRegistry.instanceDir(root, id), "cordn.sqlite")
        db.writeBytes(byteArrayOf(1, 2, 3))
        val imported = invokeJson(
            """{"instanceId":"$id","configJson":"{}","privateKeyHex":"${"ab".repeat(32)}"}"""
        ) { plugin.startInstance(it) }
        assertNotNull("identity import must not relabel existing queues", imported.rejected)
        assertTrue(imported.rejected!!.contains("Erase coordinator data before importing"))
    }

    @Test fun malformedConfigAndStatusAreHandledWithoutLosingInstanceList() {
        val id = createInstance("Corrupt files")
        val instanceDir = InstanceRegistry.instanceDir(root, id)
        File(instanceDir, "cordn-config.json").writeText("{")
        File(instanceDir, "cordn-status.json").writeText("{")
        val status = statusOf(id)
        assertEquals("stopped", status.getString("state"))
        val config = invokeJson("""{"instanceId":"$id"}""") { plugin.configInstance(it) }
        assertNull(config.rejected, config.rejected)
        assertTrue(config.resolved!!.isNull("config"))
    }

    @Test fun staleStatusFileDoesNotBlockStopOrDelete() {
        val id = createInstance("Stale")
        File(InstanceRegistry.instanceDir(root, id), "cordn-status.json").writeText(JSONObject().put("state", "running").toString())
        val status = statusOf(id); assertEquals("stopped", status.getString("state")); assertFalse(status.getBoolean("wanted"))
        val delete = invokeJson("""{"instanceId":"$id"}""") { plugin.deleteInstance(it) }; assertNull(delete.rejected, delete.rejected)
    }
}
