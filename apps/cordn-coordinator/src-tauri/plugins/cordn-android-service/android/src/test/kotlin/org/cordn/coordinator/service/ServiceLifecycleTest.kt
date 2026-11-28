package org.cordn.coordinator.service

import android.content.Intent
import android.os.Looper
import java.io.File
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

internal class FakeNative : NativeCoordinator {
    val starts = AtomicInteger()
    val entered = CountDownLatch(1)
    val stopped = CountDownLatch(1)
    val exited = CountDownLatch(1)
    val active = AtomicInteger()
    val peakActive = AtomicInteger()
    @Volatile var releaseExit = CountDownLatch(0)
    @Volatile var fail = false
    @Volatile var failure = """{"kind":"transient","message":"transport stopped"}"""
    override fun prepareStart(instanceId: String) = Unit
    override fun networkChanged(instanceId: String) = Unit
    override fun stopCoordinator(instanceId: String) { stopped.countDown() }
    override fun runCoordinator(instanceId: String, configJson: String, privateKeyHex: String, dataDir: String, runtimeWorkers: Int): String? {
        starts.incrementAndGet()
        val count = active.incrementAndGet(); peakActive.updateAndGet { maxOf(it, count) }
        entered.countDown()
        if (!fail) stopped.await(10, TimeUnit.SECONDS)
        releaseExit.await(10, TimeUnit.SECONDS)
        active.decrementAndGet(); exited.countDown()
        return if (fail) failure else null
    }
}

internal class MultiNative : NativeCoordinator {
    val started = CountDownLatch(2)
    val stops = java.util.concurrent.ConcurrentHashMap<String, CountDownLatch>()
    val exits = java.util.concurrent.ConcurrentHashMap<String, CountDownLatch>()
    override fun prepareStart(instanceId: String) {
        stops.computeIfAbsent(instanceId) { CountDownLatch(1) }
        exits.computeIfAbsent(instanceId) { CountDownLatch(1) }
    }
    override fun networkChanged(instanceId: String) = Unit
    override fun stopCoordinator(instanceId: String) { stops[instanceId]?.countDown() }
    override fun runCoordinator(instanceId: String, configJson: String, privateKeyHex: String, dataDir: String, runtimeWorkers: Int): String? {
        started.countDown(); stops.getValue(instanceId).await(10, TimeUnit.SECONDS)
        exits.getValue(instanceId).countDown(); return null
    }
}

internal class TestCoordinatorService : CordnService() {
    companion object { lateinit var fake: NativeCoordinator; var failStop = false; var failLoad = false }
    override fun persistStop(instanceId: String) {
        if (failStop) throw java.io.IOException("injected failure")
        super.persistStop(instanceId)
    }
    override fun createNative(): NativeCoordinator = fake
    override fun loadWorkerInputs(instanceId: String, instanceDir: File, intent: Intent?): Pair<String, String> {
        if (failLoad) throw java.io.IOException("injected storage failure")
        return "{}" to "test-only"
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class ServiceLifecycleTest {
    private lateinit var controller: ServiceController<TestCoordinatorService>
    private lateinit var service: TestCoordinatorService
    private lateinit var fake: FakeNative
    private val root get() = RuntimeEnvironment.getApplication().noBackupFilesDir
    @Before fun setUp() {
        root.deleteRecursively(); root.mkdirs(); InstanceRegistry.ensure(root)
        fake = FakeNative(); TestCoordinatorService.fake = fake; TestCoordinatorService.failStop = false; TestCoordinatorService.failLoad = false
        controller = Robolectric.buildService(TestCoordinatorService::class.java).create()
        service = controller.get()
    }
    @After fun tearDown() { fake.stopped.countDown(); fake.releaseExit.countDown(); controller.destroy(); root.deleteRecursively() }
    private fun wanted(value: Boolean) = CoordinationLocks.control(root, "default") { ReliabilitySettings.setWanted(root, "default", value) }
    private fun start() {
        wanted(true)
        service.onStartCommand(Intent(service, TestCoordinatorService::class.java).putExtra(CordnService.EXTRA_INSTANCE_ID, "default"), 0, 1)
        assertTrue(fake.entered.await(5, TimeUnit.SECONDS))
    }
    private fun stop() {
        wanted(false)
        service.onStartCommand(Intent(service, TestCoordinatorService::class.java).setAction(CordnService.ACTION_STOP)
            .putExtra(CordnService.EXTRA_INSTANCE_ID, "default").putExtra(CordnService.EXTRA_STOP_COMMITTED, true), 0, 2)
    }
    private fun drain() { shadowOf(Looper.getMainLooper()).idle() }
    private fun waitUntil(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        do { drain(); if (condition()) return; Thread.sleep(10) } while (System.nanoTime() < deadline)
        fail("Timed out waiting for lifecycle transition")
    }
    private fun workerReleased(): Boolean {
        val lease = CoordinationLocks.tryLease(root, "default") ?: return false
        lease.close(); return true
    }
    private fun status(): org.json.JSONObject = org.json.JSONObject(File(InstanceRegistry.instanceDir(root, "default"), "cordn-status.json").readText())
    @Test fun userStopEndsWorkerAndDoesNotRestart() {
        start(); stop(); assertTrue(fake.exited.await(5, TimeUnit.SECONDS)); waitUntil { workerReleased() }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(10))
        assertEquals(1, fake.starts.get()); assertFalse(ReliabilitySettings.wanted(root, "default"))
    }
    @Test fun userStopCancelsPendingTransientRetry() {
        fake.fail = true; start(); assertTrue(fake.exited.await(5, TimeUnit.SECONDS))
        waitUntil { runCatching { status().optInt("recoveryAttempt") > 0 }.getOrDefault(false) }
        stop(); drain(); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(10))
        assertEquals(1, fake.starts.get()); assertFalse(ReliabilitySettings.wanted(root, "default"))
    }
    @Test fun scheduledRestartWaitsForWorkerToExit() {
        fake.releaseExit = CountDownLatch(1)
        RestartSchedule.save(service, "default", true, listOf("03:00"), true)
        start()
        service.onStartCommand(Intent(service, TestCoordinatorService::class.java).setAction(CordnService.ACTION_RESTART)
            .putExtra(CordnService.EXTRA_INSTANCE_ID, "default"), 0, 2)
        assertTrue(fake.stopped.await(5, TimeUnit.SECONDS))
        drain(); assertEquals(1, fake.starts.get())
        fake.releaseExit.countDown(); assertTrue(fake.exited.await(5, TimeUnit.SECONDS))
        Thread.sleep(50); drain()
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (fake.starts.get() < 2 && System.nanoTime() < until) { Thread.sleep(10); drain() }
        assertEquals(2, fake.starts.get()); assertEquals(1, fake.peakActive.get())
    }
    @Test fun stickyRestoreStartsOnlyWantedInstances() {
        wanted(true)
        service.onStartCommand(null, 0, 1)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        assertTrue(fake.entered.await(5, TimeUnit.SECONDS))
        assertEquals(1, fake.starts.get())
        stop()
    }
    @Test fun bootRequiresOptInAndDoesNotOverrideStoppedState() {
        wanted(true)
        service.onStartCommand(Intent(service, TestCoordinatorService::class.java).setAction(CordnService.ACTION_BOOT_RESUME), 0, 1)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        assertEquals(0, fake.starts.get())
        CoordinationLocks.control(root, "default") { ReliabilitySettings.save(root, "default", "balanced", true) }
        wanted(false)
        service.onStartCommand(Intent(service, TestCoordinatorService::class.java).setAction(CordnService.ACTION_BOOT_RESUME), 0, 2)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        assertEquals(0, fake.starts.get())
    }
    @Test fun stopDuringScheduledRestartPreventsReplacement() {
        fake.releaseExit = CountDownLatch(1)
        RestartSchedule.save(service, "default", true, listOf("03:00"), true)
        start()
        service.onStartCommand(Intent(service, TestCoordinatorService::class.java).setAction(CordnService.ACTION_RESTART)
            .putExtra(CordnService.EXTRA_INSTANCE_ID, "default"), 0, 2)
        assertTrue(fake.stopped.await(5, TimeUnit.SECONDS))
        stop(); fake.releaseExit.countDown(); assertTrue(fake.exited.await(5, TimeUnit.SECONDS))
        waitUntil { workerReleased() }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(5))
        assertEquals(1, fake.starts.get()); assertFalse(ReliabilitySettings.wanted(root, "default"))
    }
    @Test fun staleStopIntentDoesNotOverrideLaterStart() {
        start(); wanted(false); wanted(true)
        service.onStartCommand(Intent(service, TestCoordinatorService::class.java).setAction(CordnService.ACTION_STOP)
            .putExtra(CordnService.EXTRA_INSTANCE_ID, "default").putExtra(CordnService.EXTRA_STOP_COMMITTED, true), 0, 2)
        assertEquals(1, fake.starts.get()); assertTrue(ReliabilitySettings.wanted(root, "default"))
        assertEquals(1L, fake.stopped.count)
    }
    @Test fun stoppingOneInstanceLeavesTheOtherWorkerActive() {
        val other = InstanceRegistry.add(root, "Other").getString("id")
        val multi = MultiNative(); TestCoordinatorService.fake = multi
        try {
            for (id in listOf("default", other)) {
                CoordinationLocks.control(root, id) { ReliabilitySettings.setWanted(root, id, true) }
                service.onStartCommand(Intent(service, TestCoordinatorService::class.java)
                    .putExtra(CordnService.EXTRA_INSTANCE_ID, id), 0, 1)
            }
            assertTrue(multi.started.await(5, TimeUnit.SECONDS))
            stop(); assertTrue(multi.exits.getValue("default").await(5, TimeUnit.SECONDS))
            waitUntil { workerReleased() }
            assertEquals(1L, multi.stops.getValue(other).count)
            assertTrue(ReliabilitySettings.wanted(root, other))
            assertNull(CoordinationLocks.tryLease(root, other))
            CoordinationLocks.control(root, other) { ReliabilitySettings.setWanted(root, other, false) }
            service.onStartCommand(Intent(service, TestCoordinatorService::class.java).setAction(CordnService.ACTION_STOP)
                .putExtra(CordnService.EXTRA_INSTANCE_ID, other).putExtra(CordnService.EXTRA_STOP_COMMITTED, true), 0, 3)
            assertTrue(multi.exits.getValue(other).await(5, TimeUnit.SECONDS))
            waitUntil { val lease = CoordinationLocks.tryLease(root, other); if (lease == null) false else { lease.close(); true } }
        } finally { multi.stops.values.forEach { it.countDown() } }
    }
    @Test fun newerStartWhileStoppingWaitsForOldWorkerLease() {
        fake.releaseExit = CountDownLatch(1)
        start(); stop()
        assertTrue(fake.stopped.await(5, TimeUnit.SECONDS))
        wanted(true)
        service.onStartCommand(Intent(service, TestCoordinatorService::class.java)
            .putExtra(CordnService.EXTRA_INSTANCE_ID, "default"), 0, 3)
        drain(); assertEquals(1, fake.starts.get())
        fake.releaseExit.countDown(); assertTrue(fake.exited.await(5, TimeUnit.SECONDS))
        waitUntil { fake.starts.get() == 2 }
        assertEquals(1, fake.peakActive.get())
    }
    @Test fun bootWithOptInStartsWantedInstance() {
        CoordinationLocks.control(root, "default") { ReliabilitySettings.save(root, "default", "balanced", true) }
        wanted(true)
        service.onStartCommand(Intent(service, TestCoordinatorService::class.java).setAction(CordnService.ACTION_BOOT_RESUME), 0, 1)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        assertTrue(fake.entered.await(5, TimeUnit.SECONDS)); assertEquals(1, fake.starts.get())
        stop()
    }
    @Test fun stickyRestoreDoesNotStartStoppedInstance() {
        wanted(false); service.onStartCommand(null, 0, 1)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        assertEquals(0, fake.starts.get()); assertFalse(ReliabilitySettings.wanted(root, "default"))
    }
    @Test fun fatalWorkerFailureBlocksAutomaticRetryAndPreservesData() {
        val data = File(InstanceRegistry.instanceDir(root, "default"), "cordn.sqlite")
        data.writeText("test data")
        fake.fail = true; fake.failure = """{"kind":"fatal","message":"fatal storage error"}"""
        start(); assertTrue(fake.exited.await(5, TimeUnit.SECONDS)); waitUntil { workerReleased() }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(10))
        assertEquals(1, fake.starts.get()); assertFalse(ReliabilitySettings.wanted(root, "default"))
        assertEquals("test data", data.readText()); assertEquals("error", status().getString("state"))
    }
    @Test fun corruptRegistryAfterForegroundStartDoesNotLoopOrReplaceData() {
        val registry = InstanceRegistry.instancesFile(root); registry.writeText("{corrupt")
        val result = service.onStartCommand(Intent(service, TestCoordinatorService::class.java)
            .putExtra(CordnService.EXTRA_INSTANCE_ID, "default"), 0, 1)
        assertEquals(android.app.Service.START_NOT_STICKY, result)
        assertEquals("{corrupt", registry.readText()); assertEquals(0, fake.starts.get())
    }
    @Test fun startupStorageFailureBlocksRetryAndPreservesIdentityAndDatabase() {
        val dir = InstanceRegistry.instanceDir(root, "default")
        val identity = File(dir, "cordn-identity.json"); identity.writeText("encrypted identity")
        val database = File(dir, "cordn.sqlite"); database.writeText("database")
        TestCoordinatorService.failLoad = true; wanted(true)
        service.onStartCommand(Intent(service, TestCoordinatorService::class.java).putExtra(CordnService.EXTRA_INSTANCE_ID, "default"), 0, 1)
        waitUntil { runCatching { status().optString("state") == "error" }.getOrDefault(false) }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(10))
        assertFalse(ReliabilitySettings.wanted(root, "default")); assertEquals(0, fake.starts.get())
        assertEquals("encrypted identity", identity.readText()); assertEquals("database", database.readText())
    }
    @Test fun failedNotificationStopKeepsErrorVisible() {
        start(); TestCoordinatorService.failStop = true
        service.onStartCommand(Intent(service, TestCoordinatorService::class.java).setAction(CordnService.ACTION_STOP), 0, 2)
        assertTrue(fake.exited.await(5, TimeUnit.SECONDS)); waitUntil { workerReleased() }
        val status = status()
        assertEquals("error", status.getString("state"))
        assertTrue(status.getString("lastError").contains("Stop could not be saved"))
    }
    @Test fun stuckScheduledRestartReportsBlockedWithoutStartingSecondWorker() {
        fake.releaseExit = CountDownLatch(1)
        RestartSchedule.save(service, "default", true, listOf("03:00"), true)
        start()
        service.onStartCommand(Intent(service, TestCoordinatorService::class.java).setAction(CordnService.ACTION_RESTART)
            .putExtra(CordnService.EXTRA_INSTANCE_ID, "default"), 0, 2)
        assertTrue(fake.stopped.await(5, TimeUnit.SECONDS))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(121))
        assertEquals(1, fake.starts.get()); assertEquals(1, fake.peakActive.get())
        assertEquals("error", status().getString("state"))
        assertTrue(status().getString("lastError").contains("Recovery blocked"))
    }
}
