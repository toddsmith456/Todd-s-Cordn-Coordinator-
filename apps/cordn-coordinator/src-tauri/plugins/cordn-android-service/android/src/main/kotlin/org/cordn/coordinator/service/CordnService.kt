package org.cordn.coordinator.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.AtomicFile
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject

internal open class CordnService : Service() {
    private data class Worker(
        val instanceId: String,
        val running: AtomicBoolean = AtomicBoolean(false),
        val recoveryPolicy: RecoveryPolicy = RecoveryPolicy(),
        var recoveryPending: Boolean = false,
        var stopPersistenceFailed: Boolean = false,
        var restartRequested: Boolean = false,
        var restartWakeLock: PowerManager.WakeLock? = null,
        var notificationText: String = "Starting coordinator…",
        var generation: Long = 0,
        var transitionEpoch: Long = 0,
        var noRelaySince: Long = 0,
        var stalledSince: Long = 0,
        var repairAt: Long = 0,
        var repairAttempts: Int = 0,
        var nextAutomaticRestart: Long = 0,
        var automaticAttempts: Int = 0,
        var healthySince: Long = 0,
        var healthVersion: Long = 0,
        var lastSnapshotProgress: Long = 0,
        var desiredGeneration: Long = 0,
        var lease: CoordinationLocks.Lease? = null,
    )

    protected open fun createNative(): NativeCoordinator = CordnNative()
    private val native: NativeCoordinator by lazy { createNative() }
    private val workers = ConcurrentHashMap<String, Worker>()
    private val handler = Handler(Looper.getMainLooper())
    private var networkCallback: android.net.ConnectivityManager.NetworkCallback? = null
    private var lastNetwork: android.net.Network? = null
    private var networkValidated = false
    private var destroyed = false
    private var lastStartId = 0
    private var previousElapsed = android.os.SystemClock.elapsedRealtime()
    private var previousUptime = android.os.SystemClock.uptimeMillis()

    private val healthTick = object : Runnable {
        override fun run() {
            val elapsed = android.os.SystemClock.elapsedRealtime()
            val uptime = android.os.SystemClock.uptimeMillis()
            val slept = (elapsed - previousElapsed) - (uptime - previousUptime) > 30_000L
            previousElapsed = elapsed; previousUptime = uptime
            for (worker in workers.values) supervise(worker, uptime, slept)
            updateNotification()
            handler.postDelayed(this, 30_000L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        handler.post(healthTick)
        val manager = getSystemService(CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val callback = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: android.net.Network, caps: android.net.NetworkCapabilities) {
                if (caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                    handler.post {
                        if (lastNetwork != network || !networkValidated) {
                            lastNetwork = network
                            networkValidated = true
                            for ((id, w) in workers) {
                                if (w.running.get() && !w.recoveryPolicy.stopped) native.networkChanged(id)
                            }
                        }
                    }
                } else {
                    handler.post { if (lastNetwork == network) networkValidated = false }
                }
            }
            override fun onLost(network: android.net.Network) {
                handler.post { if (lastNetwork == network) { lastNetwork = null; networkValidated = false } }
            }
        }
        runCatching { manager.registerDefaultNetworkCallback(callback); networkCallback = callback }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        // Promote before registry recovery/migration, which may copy a large
        // database and otherwise exceed Android's foreground-start deadline.
        promoteToForeground()
        try { InstanceRegistry.ensure(noBackupFilesDir) }
        catch (_: Exception) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelfResult(lastStartId)
            return START_NOT_STICKY // preserve data; a corrupt registry must not cause a restart loop
        }

        if (intent == null || intent.action == ACTION_BOOT_RESUME) {
            val boot = intent?.action == ACTION_BOOT_RESUME
            var restoreIndex = 0
            for (item in InstanceRegistry.list(noBackupFilesDir)) {
                val id = item.optString("id")
                val restore = runCatching {
                    CoordinationLocks.control(noBackupFilesDir, id) {
                        ReliabilitySettings.wanted(noBackupFilesDir, id) &&
                            (!boot || ReliabilitySettings.read(noBackupFilesDir, id).optBoolean("resumeAfterBoot", false))
                    }
                }.getOrDefault(false)
                if (restore) {
                    val w = workers.getOrPut(id) { Worker(id) }
                    if (w.running.get() || w.recoveryPending) continue
                    w.recoveryPolicy.stopped = false
                    w.recoveryPending = true
                    val epoch = ++w.transitionEpoch
                    val delay = restoreIndex++ * 2_000L + kotlin.random.Random.nextLong(0L, 500L)
                    handler.postDelayed({
                        if (w.transitionEpoch == epoch && w.recoveryPending && !w.recoveryPolicy.stopped) {
                            w.recoveryPending = false
                            startWorker(w, null)
                        }
                    }, delay)
                }
            }
            if (!anyRunning()) { maybeStopService(); return START_NOT_STICKY }
            return START_STICKY
        }

        val instanceId = intent.getStringExtra(EXTRA_INSTANCE_ID)?.takeIf { it.isNotBlank() }
            ?: InstanceRegistry.defaultInstanceId(noBackupFilesDir)

        if (intent?.action == ACTION_RESTART) {
            val w = workers[instanceId]
            runCatching { RestartSchedule.schedule(this, instanceId) }
            if (w != null && !w.recoveryPolicy.stopped && w.running.get() && !w.restartRequested && RestartSchedule.read(this, instanceId).optBoolean("enabled") && RestartSchedule.allowed(this)) {
                w.restartRequested = true
                w.restartWakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:scheduled-restart:$instanceId")
                    .apply { acquire(120_000L) }
                writeStatus(instanceId, "stopping")
                native.stopCoordinator(instanceId)
                reportBlockedRestartAfterDeadline(w)
            } else if (w == null || !w.running.get()) {
                maybeStopService()
            }
            return if (anyRunning()) START_STICKY else START_NOT_STICKY
        }

        if (intent?.action == ACTION_STOP) {
            val targetIds = if (intent.hasExtra(EXTRA_INSTANCE_ID)) listOf(instanceId)
                else InstanceRegistry.list(noBackupFilesDir).map { it.getString("id") }
            for (id in targetIds) {
                try {
                    CoordinationLocks.control(noBackupFilesDir, id) {
                        // Skip a queued Stop superseded by a later explicit Start.
                        if (intent.getBooleanExtra(EXTRA_STOP_COMMITTED, false)) {
                            if (ReliabilitySettings.wanted(noBackupFilesDir, id)) return@control
                        } else persistStop(id)
                        val w = workers[id] ?: return@control
                        RecoveryJournal.record(InstanceRegistry.instanceDir(noBackupFilesDir, id), "stop")
                        w.stopPersistenceFailed = false
                        w.transitionEpoch++
                        w.recoveryPolicy.stopped = true
                        w.recoveryPending = false
                        w.restartRequested = false
                        if (w.running.get()) { writeStatus(id, "stopping"); native.stopCoordinator(id) }
                        else writeStatus(id, "stopped")
                    }
                } catch (e: Exception) {
                    workers[id]?.let { w ->
                        w.stopPersistenceFailed = true
                        w.transitionEpoch++; w.recoveryPolicy.stopped = true; w.recoveryPending = false; w.restartRequested = false
                        if (w.running.get()) native.stopCoordinator(id)
                    }
                    writeStatus(id, "error", "Stop could not be saved; check device storage")
                }
            }
            if (!anyRunning()) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelfResult(lastStartId)
                return START_NOT_STICKY
            }
            updateNotification()
            return START_STICKY
        }

        val worker = workers.getOrPut(instanceId) { Worker(instanceId) }
        val desired = runCatching { CoordinationLocks.control(noBackupFilesDir, instanceId) {
            ReliabilitySettings.wanted(noBackupFilesDir, instanceId) to ReliabilitySettings.generation(noBackupFilesDir, instanceId)
        } }.getOrDefault(false to 0L)
        if (!desired.first) { maybeStopService(); return if (anyRunning()) START_STICKY else START_NOT_STICKY }
        // If a Stop is already in flight, restart only after the old worker exits.
        if (worker.running.get()) {
            worker.desiredGeneration = desired.second
            if (worker.recoveryPolicy.stopped) worker.restartRequested = true
        }
        worker.transitionEpoch++
        worker.stopPersistenceFailed = false
        worker.recoveryPolicy.stopped = false
        worker.recoveryPending = false
        worker.recoveryPolicy.reset()
        startWorker(worker, intent)
        return START_STICKY
    }

    private fun startWorker(worker: Worker, intent: Intent?) {
        val instanceId = worker.instanceId
        if (!worker.running.compareAndSet(false, true)) return
        try {
            worker.lease = CoordinationLocks.control(noBackupFilesDir, instanceId) {
                if (!ReliabilitySettings.wanted(noBackupFilesDir, instanceId) || InstanceRegistry.find(noBackupFilesDir, instanceId) == null) null
                else {
                    val generation = ReliabilitySettings.generation(noBackupFilesDir, instanceId)
                    CoordinationLocks.tryLease(noBackupFilesDir, instanceId)?.also { worker.desiredGeneration = generation }
                }
            }
            if (worker.lease == null) {
                worker.running.set(false)
                writeStatus(instanceId, "error", "Stopped or coordinator worker is still active")
                maybeStopService(); return
            }
        } catch (e: Exception) {
            worker.running.set(false); writeStatus(instanceId, "error", "Unable to acquire coordinator safety lock")
            maybeStopService(); return
        }
        worker.generation++
        worker.noRelaySince = 0; worker.stalledSince = 0; worker.repairAt = 0; worker.repairAttempts = 0
        worker.healthySince = 0; worker.healthVersion = 0; worker.lastSnapshotProgress = android.os.SystemClock.uptimeMillis()
        worker.notificationText = "Starting coordinator…"
        try {
            val instanceDir = InstanceRegistry.instanceDir(noBackupFilesDir, instanceId)
            // Prepare the cancellation flag before the worker starts: Stop can then win
            // even while identity/configuration I/O is still in progress.
            native.prepareStart(instanceId)
            writeStatus(instanceId, "starting")
            val memory = android.app.ActivityManager.MemoryInfo()
            val manager = getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager
            manager.getMemoryInfo(memory)
            val runtimeWorkers = ResourceProfile.runtimeWorkers(memory.totalMem, Runtime.getRuntime().availableProcessors(), manager.isLowRamDevice)
            RecoveryJournal.record(instanceDir, "start")
            Thread({
                val error = try {
                    val inputs = CoordinationLocks.control(noBackupFilesDir, instanceId) {
                        if (!ReliabilitySettings.wanted(noBackupFilesDir, instanceId)) null else {
                            loadWorkerInputs(instanceId, instanceDir, intent)
                        }
                    }
                    if (inputs == null) null else native.runCoordinator(instanceId, inputs.first, inputs.second, instanceDir.absolutePath, runtimeWorkers)
                } catch (e: Throwable) {
                    val safe = when {
                        e.message?.startsWith("Stored identity") == true -> "Stored identity is unavailable or unreadable; original data preserved"
                        e.message?.startsWith("Identity ") == true -> "Identity is missing; existing data was preserved"
                        else -> "Coordinator startup failed; check identity, configuration, and storage"
                    }
                    JSONObject().put("kind", "fatal").put("message", safe).toString()
                }
                Handler(Looper.getMainLooper()).post {
                    worker.running.set(false)
                    worker.lease?.close(); worker.lease = null
                    if (destroyed) return@post
                    val stillWanted = runCatching { CoordinationLocks.control(noBackupFilesDir, instanceId) { ReliabilitySettings.wanted(noBackupFilesDir, instanceId) } }.getOrDefault(false)
                    if (!stillWanted) { worker.recoveryPolicy.stopped = true; worker.restartRequested = false; worker.recoveryPending = false }
                    if (worker.restartRequested && !worker.recoveryPolicy.stopped && (error == null || NativeFailure.parse(error).transient)) {
                        worker.restartRequested = false
                        startWorker(worker, null)
                        Handler(Looper.getMainLooper()).postDelayed({ releaseRestartWakeLock(worker) }, 30_000L)
                    } else if (error != null && !worker.recoveryPolicy.stopped) {
                        val failure = NativeFailure.parse(error)
                        if (!failure.transient) {
                            RecoveryJournal.record(instanceDir, "startup-error")
                            worker.restartRequested = false
                            runCatching { CoordinationLocks.control(noBackupFilesDir, instanceId) { ReliabilitySettings.blockIfGeneration(noBackupFilesDir, instanceId, worker.desiredGeneration) } }
                            writeStatus(instanceId, "error", failure.message)
                            releaseRestartWakeLock(worker)
                            maybeStopService()
                        } else {
                            val baseDelay = worker.recoveryPolicy.scheduleRetry(android.os.SystemClock.elapsedRealtime())
                            if (baseDelay != null) {
                                val delayMs = RecoveryPolicy.jittered(baseDelay, kotlin.random.Random.nextInt(80, 121))
                                worker.recoveryPending = true
                                RecoveryJournal.record(InstanceRegistry.instanceDir(noBackupFilesDir, instanceId), "retry")
                                val attempt = worker.recoveryPolicy.attemptCount()
                                val nextRetryAt = System.currentTimeMillis() + delayMs
                                writeStatus(instanceId, "starting", error = failure.message, recoveryAttempt = attempt, nextRetryAt = nextRetryAt)
                                worker.notificationText = "Recovering — attempt $attempt, retrying in ${formatDelay(delayMs)}"
                                updateNotification()
                                releaseRestartWakeLock(worker)
                                val retryEpoch = worker.transitionEpoch
                                val retryGeneration = worker.generation
                                handler.postDelayed({
                                    if (worker.transitionEpoch == retryEpoch && worker.generation == retryGeneration && worker.recoveryPending && !worker.recoveryPolicy.stopped && !worker.running.get()) {
                                        worker.recoveryPending = false
                                        startWorker(worker, null)
                                    }
                                }, delayMs)
                            } else {
                                writeStatus(instanceId, "stopped")
                                releaseRestartWakeLock(worker)
                                maybeStopService()
                            }
                        }
                    } else {
                        if (worker.stopPersistenceFailed) writeStatus(instanceId, "error", "Stop could not be saved; check device storage and retry Stop")
                        else if (error != null && !worker.recoveryPolicy.stopped) writeStatus(instanceId, "error", NativeFailure.parse(error).message)
                        else writeStatus(instanceId, "stopped")
                        releaseRestartWakeLock(worker)
                        maybeStopService()
                    }
                }
            }, "cordn-coordinator-$instanceId").start()
        } catch (error: Exception) {
            worker.running.set(false)
            worker.lease?.close(); worker.lease = null
            releaseRestartWakeLock(worker)
            RecoveryJournal.record(InstanceRegistry.instanceDir(noBackupFilesDir, instanceId), "startup-error")
            runCatching { CoordinationLocks.control(noBackupFilesDir, instanceId) { ReliabilitySettings.blockIfGeneration(noBackupFilesDir, instanceId, worker.desiredGeneration) } }
            writeStatus(instanceId, "error", error.message ?: error.toString())
            maybeStopService()
        }
        updateNotification()
    }

    // Local evidence only. Quiet groups do not count as failures or prove delivery.
    private fun supervise(worker: Worker, now: Long, slept: Boolean) {
        if (!worker.running.get() || worker.recoveryPolicy.stopped || worker.restartRequested) return
        val wanted = runCatching { CoordinationLocks.control(noBackupFilesDir, worker.instanceId) { ReliabilitySettings.wanted(noBackupFilesDir, worker.instanceId) } }.getOrDefault(false)
        if (!wanted) {
            worker.transitionEpoch++; worker.recoveryPolicy.stopped = true; worker.recoveryPending = false; worker.restartRequested = false
            writeStatus(worker.instanceId, "stopping"); native.stopCoordinator(worker.instanceId); return
        }
        if (slept) {
            worker.noRelaySince = 0; worker.stalledSince = 0; worker.repairAt = 0; worker.repairAttempts = 0
            worker.lastSnapshotProgress = now; worker.healthySince = 0; return
        }
        val dir = InstanceRegistry.instanceDir(noBackupFilesDir, worker.instanceId)
        val health = CoordinatorHealth.read(dir)
        val version = health?.optLong("updatedAt", 0) ?: 0
        if (version > 0 && version != worker.healthVersion) { worker.healthVersion = version; worker.lastSnapshotProgress = now }
        val noProgress = now - worker.lastSnapshotProgress >= 180_000L
        val mode = runCatching { CoordinationLocks.control(noBackupFilesDir, worker.instanceId) { ReliabilitySettings.read(noBackupFilesDir, worker.instanceId).optString("mode", "balanced") } }.getOrDefault("conservative")
        val stalled = noProgress || (health?.optLong("loopAgeMs", 0) ?: 0) > 180_000L || (health?.optBoolean("criticalTaskFailed") ?: false)
        if (stalled) { if (worker.stalledSince == 0L) worker.stalledSince = now } else worker.stalledSince = 0
        val noRelays = networkValidated && (health?.optInt("totalRelays", 0) ?: 0) > 0 && (health?.optInt("connectedRelays", 0) ?: 0) == 0
        if (noRelays && !noProgress) {
            if (worker.noRelaySince == 0L) worker.noRelaySince = now
            if (RecoveryDecisions.repairDue(now, worker.noRelaySince, worker.repairAt, worker.repairAttempts)) {
                native.networkChanged(worker.instanceId); RecoveryJournal.record(dir, "network-repair"); worker.repairAt = now; worker.repairAttempts++
            }
        } else { worker.noRelaySince = 0; worker.repairAt = 0; worker.repairAttempts = 0 }
        if (!stalled && networkValidated && (health?.optInt("connectedRelays", 0) ?: 0) > 0) {
            if (worker.healthySince == 0L) worker.healthySince = now
            if (now - worker.healthySince >= HEALTHY_RESET_MS) { worker.automaticAttempts = 0; worker.nextAutomaticRestart = 0; worker.recoveryPolicy.reset() }
        } else worker.healthySince = 0
        worker.notificationText = when {
            stalled -> "Coordinator degraded — delivery unverified"
            !networkValidated -> "Waiting for network — delivery unverified"
            noRelays -> "Waiting for relay connection"
            else -> "Coordinator running — delivery unverified"
        }
        if (RecoveryDecisions.restartDue(mode, now, worker.stalledSince, worker.repairAt, worker.repairAttempts, worker.nextAutomaticRestart)) {
            worker.automaticAttempts = (worker.automaticAttempts + 1).coerceAtMost(7)
            val base = RecoveryPolicy.delayForAttempt(worker.automaticAttempts).coerceAtLeast(600_000L)
            worker.nextAutomaticRestart = now + RecoveryPolicy.jittered(base, kotlin.random.Random.nextInt(80, 121))
            worker.restartRequested = true; RecoveryJournal.record(dir, "restart")
            worker.notificationText = "Recovering coordinator…"
            writeStatus(worker.instanceId, "stopping"); native.stopCoordinator(worker.instanceId)
            reportBlockedRestartAfterDeadline(worker)
        }
    }

    private fun reportBlockedRestartAfterDeadline(worker: Worker) {
        val generation = worker.generation
        val epoch = worker.transitionEpoch
        handler.postDelayed({
            if (worker.generation == generation && worker.transitionEpoch == epoch && worker.running.get() && worker.restartRequested) {
                RecoveryJournal.record(InstanceRegistry.instanceDir(noBackupFilesDir, worker.instanceId), "blocked")
                worker.notificationText = "Recovery blocked — open app to check"
                writeStatus(worker.instanceId, "error", "Recovery blocked: coordinator did not stop; no second worker was started")
                updateNotification()
            }
        }, 120_000L)
    }

    private fun anyRunning(): Boolean = workers.values.any { it.running.get() || it.recoveryPending }

    private fun maybeStopService() {
        updateNotification()
        if (!anyRunning()) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelfResult(lastStartId)
        }
    }

    private fun updateNotification() {
        if (anyRunning()) promoteToForeground()
    }

    private fun formatDelay(delayMs: Long): String {
        val totalSeconds = (delayMs / 1000).coerceAtLeast(1)
        val minutes = totalSeconds / 60
        val seconds = totalSeconds % 60
        return if (minutes <= 0) "${seconds}s" else if (seconds == 0L) "${minutes}m" else "${minutes}m ${seconds}s"
    }

    private fun releaseRestartWakeLock(worker: Worker) {
        worker.restartWakeLock?.let { if (it.isHeld) it.release() }
        worker.restartWakeLock = null
    }

    override fun onDestroy() {
        destroyed = true
        handler.removeCallbacksAndMessages(null)
        networkCallback?.let { callback ->
            runCatching { (getSystemService(CONNECTIVITY_SERVICE) as android.net.ConnectivityManager).unregisterNetworkCallback(callback) }
        }
        for ((id, w) in workers) {
            w.recoveryPolicy.stopped = true
            w.recoveryPending = false
            w.restartRequested = false
            releaseRestartWakeLock(w)
            if (w.running.get()) native.stopCoordinator(id)
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun promoteToForeground() {
        val openIntent = packageManager.getLaunchIntentForPackage(packageName)
        val openPendingIntent = openIntent?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
        val stopPendingIntent = PendingIntent.getService(
            this, 1, Intent(this, CordnService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val runningCount = workers.values.count { it.running.get() }
        val recoveringCount = workers.values.count { it.recoveryPending }
        val text = when {
            runningCount <= 0 && recoveringCount > 0 -> "Recovering $recoveringCount coordinator${if (recoveringCount == 1) "" else "s"}…"
            runningCount == 1 -> {
                val w = workers.values.firstOrNull { it.running.get() }
                w?.notificationText ?: "1 coordinator running"
            }
            runningCount > 1 -> "$runningCount coordinators running"
            else -> "Starting coordinator…"
        }
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_cordn)
            .setContentTitle("Todd's Coordinator")
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPendingIntent)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true)
            .addAction(R.drawable.ic_stat_cordn, "Stop all", stopPendingIntent)
            .build()
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Cordn coordinator", NotificationManager.IMPORTANCE_LOW),
            )
        }
    }

    protected open fun persistStop(instanceId: String) = ReliabilitySettings.setWanted(noBackupFilesDir, instanceId, false)

    protected open fun loadWorkerInputs(instanceId: String, instanceDir: File, intent: Intent?): Pair<String, String> {
        instanceDir.mkdirs()
        val config = intent?.getStringExtra(EXTRA_CONFIG)?.also { persistConfig(instanceId, it) } ?: readConfig(instanceId)
        val key = IdentityStore(this, instanceDir, IdentityStore.aliasFor(instanceId)).getOrCreate(intent?.getStringExtra(EXTRA_PRIVATE_KEY))
        return config to key
    }

    private fun persistConfig(instanceId: String, value: String) {
        val file = AtomicFile(InstanceRegistry.instanceDir(noBackupFilesDir, instanceId).resolve("cordn-config.json"))
        file.baseFile.parentFile?.mkdirs()
        val output = file.startWrite()
        try { output.write(value.toByteArray()); file.finishWrite(output) }
        catch (error: Exception) { file.failWrite(output); throw error }
    }

    private fun readConfig(instanceId: String): String =
        AtomicFile(InstanceRegistry.instanceDir(noBackupFilesDir, instanceId).resolve("cordn-config.json"))
            .openRead().bufferedReader().use { it.readText() }

    private fun writeStatus(instanceId: String, state: String, error: String? = null, recoveryAttempt: Int = 0, nextRetryAt: Long? = null) {
        val instanceDir = InstanceRegistry.instanceDir(noBackupFilesDir, instanceId)
        instanceDir.mkdirs()
        val statusFile = File(instanceDir, "cordn-status.json")
        val previous = if (statusFile.exists()) runCatching { JSONObject(statusFile.readText()) }.getOrNull() else null
        val status = JSONObject().put("state", state)
        if (previous != null && previous.has("publicKey") && !previous.isNull("publicKey")) status.put("publicKey", previous.optString("publicKey"))
        val lastError = when {
            error != null -> error
            state == "stopped" -> null
            previous != null && previous.has("lastError") && !previous.isNull("lastError") -> previous.optString("lastError")
            else -> null
        }
        if (lastError != null) status.put("lastError", lastError)
        if (recoveryAttempt > 0) status.put("recoveryAttempt", recoveryAttempt)
        if (nextRetryAt != null) status.put("nextRetryAt", nextRetryAt)
        val file = AtomicFile(statusFile)
        val output = file.startWrite()
        try { output.write(status.toString().toByteArray()); file.finishWrite(output) }
        catch (_: Exception) { file.failWrite(output) }
    }

    companion object {
        const val ACTION_RESTART = "com.toddsmith456.cordn.coordinator.SCHEDULED_RESTART"
        const val ACTION_STOP = "org.cordn.coordinator.STOP"
        const val ACTION_BOOT_RESUME = "org.cordn.coordinator.BOOT_RESUME"
        const val EXTRA_CONFIG = "config"
        const val EXTRA_PRIVATE_KEY = "privateKey"
        const val EXTRA_INSTANCE_ID = "instanceId"
        const val EXTRA_STOP_COMMITTED = "stopCommitted"
        private const val CHANNEL_ID = "cordn-coordinator"
        private const val NOTIFICATION_ID = 4101
        private const val HEALTHY_RESET_MS = 300_000L
    }
}

internal object InstanceRegistry {
    private const val FILE = "instances.json"
    const val DEFAULT_ID = "default"
    const val DEFAULT_NAME = "Coordinator 1"
    const val MAX = 5

    fun instancesFile(root: File): File = File(root, FILE)
    fun instancesDir(root: File): File = File(root, "instances")
    fun instanceDir(root: File, id: String): File = File(instancesDir(root), id)

    fun ensure(root: File): JSONArray = CoordinationLocks.control(root, "__registry__") { ensureUnlocked(root) }

    private fun ensureUnlocked(root: File): JSONArray {
        val file = instancesFile(root)
        if (file.exists() || File(file.path + ".bak").exists()) {
            val existing = try { AtomicFile(file).openRead().bufferedReader().use { JSONArray(it.readText()) } }
                catch (e: Exception) { throw IllegalStateException("Coordinator registry unreadable; data preserved", e) }
            require(existing.length() > 0) { "Coordinator registry empty; data preserved" }
            return existing
        }

        val hasLegacy = listOf("cordn-config.json","cordn-identity.json","cordn-status.json","cordn.sqlite","cordn.log").any { File(root, it).exists() }
        val existingDirs = instancesDir(root).listFiles()?.filter { it.isDirectory && !it.listFiles().isNullOrEmpty() } ?: emptyList()
        check(existingDirs.none { it.name != DEFAULT_ID } && (existingDirs.isEmpty() || hasLegacy)) {
            "Coordinator registry is missing while instance data exists; data was preserved"
        }
        val id = DEFAULT_ID
        val dir = instanceDir(root, id)
        dir.mkdirs()
        if (hasLegacy) {
            for (name in listOf("cordn-config.json","cordn-identity.json","cordn-status.json","cordn-health.json","cordn.log","cordn-restart-schedule.json","cordn.sqlite","cordn.sqlite-wal","cordn.sqlite-shm")) {
                val src = File(root, name)
                if (!src.exists()) continue
                val dst = File(dir, name)
                if (!dst.exists()) {
                    val temp = File(dir, "$name.migrating")
                    src.inputStream().use { input -> java.io.FileOutputStream(temp).use { out -> input.copyTo(out); out.fd.sync() } }
                    check(temp.renameTo(dst)) { "Could not migrate data; original preserved" }
                }
                fun digest(file: File): ByteArray {
                    val md = java.security.MessageDigest.getInstance("SHA-256")
                    file.inputStream().use { input ->
                        val bytes = ByteArray(64 * 1024)
                        while (true) { val n = input.read(bytes); if (n < 0) break; md.update(bytes, 0, n) }
                    }
                    return md.digest()
                }
                check(src.length() == dst.length() && digest(src).contentEquals(digest(dst))) { "Migration mismatch; original preserved" }
            }
        }
        val arr = JSONArray().put(JSONObject().put("id", id).put("name", DEFAULT_NAME).put("createdAt", System.currentTimeMillis()))
        write(root, arr)
        // Keep legacy originals rather than risk data loss on interrupted migration.
        return arr
    }

    fun list(root: File): List<JSONObject> {
        val arr = ensure(root)
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
    }

    fun write(root: File, arr: JSONArray) {
        val file = AtomicFile(instancesFile(root))
        val out = file.startWrite()
        try { out.write(arr.toString().toByteArray()); file.finishWrite(out) } catch (e: Exception) { file.failWrite(out); throw e }
    }

    fun add(root: File, name: String): JSONObject = CoordinationLocks.control(root, "__registry__") {
        val arr = ensureUnlocked(root)
        if (arr.length() >= MAX) throw IllegalStateException("Maximum of $MAX coordinators allowed")
        var id = "c${System.currentTimeMillis()}"
        var suffix = 0
        val existingIds = (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optString("id") }.toSet()
        while (id in existingIds) { suffix++; id = "c${System.currentTimeMillis()}-$suffix" }
        val obj = JSONObject().put("id", id).put("name", name).put("createdAt", System.currentTimeMillis())
        arr.put(obj)
        instanceDir(root, id).mkdirs()
        write(root, arr)
        return@control obj
    }

    fun rename(root: File, instanceId: String, name: String): JSONObject = CoordinationLocks.control(root, "__registry__") {
        val arr = ensureUnlocked(root)
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("id") == instanceId) { o.put("name", name); write(root, arr); return@control o }
        }
        throw IllegalArgumentException("unknown instance: $instanceId")
    }

    fun remove(root: File, instanceId: String): JSONArray = CoordinationLocks.control(root, "__registry__") {
        val arr = ensureUnlocked(root)
        if (arr.length() <= 1) throw IllegalStateException("At least one coordinator is required")
        val next = JSONArray()
        var found = false
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("id") == instanceId) { found = true } else next.put(o)
        }
        if (!found) throw IllegalArgumentException("unknown instance: $instanceId")
        write(root, next)
        val dir = instanceDir(root, instanceId)
        if (dir.exists() && dir.path.startsWith(instancesDir(root).path)) dir.deleteRecursively()
        return@control next
    }

    fun defaultInstanceId(root: File): String {
        val list = list(root)
        return list.firstOrNull { it.optString("id") == DEFAULT_ID }?.optString("id") ?: list.firstOrNull()?.optString("id") ?: DEFAULT_ID
    }

    fun find(root: File, instanceId: String): JSONObject? = list(root).firstOrNull { it.optString("id") == instanceId }
}
