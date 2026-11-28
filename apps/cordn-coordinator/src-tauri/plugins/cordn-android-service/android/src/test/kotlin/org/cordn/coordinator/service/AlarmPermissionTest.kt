package org.cordn.coordinator.service

import android.app.AlarmManager
import android.content.Context
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31])
class AlarmPermissionTest {
    @Test fun permissionDenialDoesNotPretendAlarmIsScheduled() {
        val ctx = RuntimeEnvironment.getApplication()
        val root = ctx.noBackupFilesDir
        root.deleteRecursively(); root.mkdirs(); InstanceRegistry.ensure(root)
        val manager = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        try {
            ShadowAlarmManager.setCanScheduleExactAlarms(false)
            try { RestartSchedule.save(ctx, "default", true, listOf("03:00"), true); fail("must require permission") }
            catch (_: IllegalArgumentException) { assertFalse(RestartSchedule.read(ctx, "default").optBoolean("enabled")) }
            ShadowAlarmManager.setCanScheduleExactAlarms(true)
            RestartSchedule.save(ctx, "default", true, listOf("03:00"), true)
            assertEquals(1, shadowOf(manager).scheduledAlarms.size)
            ShadowAlarmManager.setCanScheduleExactAlarms(false)
            RestartSchedule.schedule(ctx, "default")
            assertTrue(shadowOf(manager).scheduledAlarms.isEmpty())
            val response = RestartSchedule.response(ctx, "default")
            assertFalse(response.getBoolean("exactAlarmAllowed")); assertTrue(response.isNull("nextAlarm"))
            assertTrue(response.getBoolean("enabled")) // retains the user's choice until access returns
        } finally { ShadowAlarmManager.setCanScheduleExactAlarms(true); root.deleteRecursively() }
    }
}
