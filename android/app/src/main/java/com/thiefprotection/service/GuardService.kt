package com.thiefprotection.service

import android.app.Notification
import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.IBinder
import android.os.PowerManager
import android.telephony.TelephonyManager
import androidx.core.app.NotificationCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.thiefprotection.R
import com.thiefprotection.ThiefProtectionApp
import com.thiefprotection.camera.SilentCameraManager
import com.thiefprotection.data.IncidentRepository
import com.thiefprotection.data.IncidentType
import com.thiefprotection.receiver.DeviceAdminReceiver
import com.thiefprotection.receiver.PowerReceiver
import com.thiefprotection.receiver.SimChangeReceiver
import com.thiefprotection.ui.MainActivity
import com.thiefprotection.util.LocationHelper
import com.thiefprotection.util.PrefsManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class GuardService : LifecycleService() {

    private lateinit var cameraManager: SilentCameraManager
    private lateinit var locationHelper: LocationHelper
    private lateinit var incidentRepository: IncidentRepository
    private lateinit var devicePolicyManager: DevicePolicyManager
    private lateinit var adminComponent: ComponentName
    private lateinit var wakeLock: PowerManager.WakeLock

    private val simChangeReceiver = SimChangeReceiver()
    private val powerReceiver = PowerReceiver()

    private var captureJob: Job? = null
    private var sirenJob: Job? = null
    private var toneGenerator: ToneGenerator? = null

    private var failedUnlockCount = 0
    private val failedUnlockThreshold get() = PrefsManager.failedUnlockThreshold

    override fun onCreate() {
        super.onCreate()
        val app = application as ThiefProtectionApp
        incidentRepository = app.incidentRepository
        cameraManager = SilentCameraManager(this)
        locationHelper = LocationHelper(this)
        devicePolicyManager = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        adminComponent = ComponentName(this, DeviceAdminReceiver::class.java)

        acquireWakeLock()
        registerDynamicReceivers()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        startForeground(NOTIFICATION_ID, buildNotification())

        intent?.let { handleCommand(it) }

        return START_STICKY
    }

    private fun handleCommand(intent: Intent) {
        when (intent.getStringExtra(EXTRA_COMMAND)) {
            CMD_TRIGGER_CAPTURE -> {
                val triggerType = intent.getStringExtra(EXTRA_TRIGGER_TYPE) ?: IncidentType.UNKNOWN.name
                triggerCapture(IncidentType.valueOf(triggerType))
            }
            CMD_FAILED_UNLOCK -> {
                failedUnlockCount++
                if (failedUnlockCount >= failedUnlockThreshold) {
                    failedUnlockCount = 0
                    triggerCapture(IncidentType.FAILED_UNLOCK)
                }
            }
            CMD_LOCK_DEVICE -> lockDevice()
            CMD_SOUND_SIREN -> soundSiren()
            CMD_STOP_SIREN -> stopSiren()
            CMD_WIPE_DEVICE -> wipeDevice()
            CMD_STOP_SERVICE -> stopSelf()
        }
    }

    // ─────────────────────────────────────────────
    // Core capture pipeline
    // ─────────────────────────────────────────────

    fun triggerCapture(type: IncidentType) {
        if (!PrefsManager.isGuardEnabled) return
        if (captureJob?.isActive == true) return // already capturing

        captureJob = lifecycleScope.launch(Dispatchers.IO) {
            val location = locationHelper.getLastKnownLocation()

            // Create incident record immediately
            val incidentId = incidentRepository.createIncident(
                type = type,
                latitude = location?.latitude,
                longitude = location?.longitude
            )

            val photoPaths = mutableListOf<String>()

            // Front camera burst (3–5 shots)
            val frontBurstCount = PrefsManager.burstCount
            repeat(frontBurstCount) { i ->
                val path = cameraManager.capturePhoto(
                    useFrontCamera = true,
                    incidentId = incidentId,
                    index = i
                )
                path?.let { photoPaths.add(it) }
                delay(1200L) // 1.2 seconds between shots
            }

            // Rear camera (1 shot for surroundings context)
            val rearPath = cameraManager.capturePhoto(
                useFrontCamera = false,
                incidentId = incidentId,
                index = 99
            )
            rearPath?.let { photoPaths.add(it) }

            // Update incident with photo paths
            incidentRepository.updateIncidentPhotos(incidentId, photoPaths)

            // Schedule upload (respects network availability)
            incidentRepository.scheduleUpload(incidentId)

            // Send immediate SMS alert
            if (PrefsManager.smsAlertsEnabled) {
                sendSmsAlert(type, location?.latitude, location?.longitude)
            }

            // Post local notification
            postAlertNotification(type, incidentId)
        }
    }

    // ─────────────────────────────────────────────
    // Remote commands
    // ─────────────────────────────────────────────

    private fun lockDevice() {
        if (devicePolicyManager.isAdminActive(adminComponent)) {
            devicePolicyManager.lockNow()
        }
    }

    private fun soundSiren() {
        sirenJob = lifecycleScope.launch {
            toneGenerator = ToneGenerator(AudioManager.STREAM_ALARM, 100)
            val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            audioManager.setStreamVolume(
                AudioManager.STREAM_ALARM,
                audioManager.getStreamMaxVolume(AudioManager.STREAM_ALARM),
                0
            )
            repeat(60) { // sound for ~60 seconds
                if (sirenJob?.isActive == true) {
                    toneGenerator?.startTone(ToneGenerator.TONE_CDMA_EMERGENCY_RINGBACK, 1000)
                    delay(1100L)
                }
            }
        }
    }

    private fun stopSiren() {
        sirenJob?.cancel()
        toneGenerator?.stopTone()
        toneGenerator?.release()
        toneGenerator = null
    }

    private fun wipeDevice() {
        if (devicePolicyManager.isAdminActive(adminComponent)) {
            devicePolicyManager.wipeData(DevicePolicyManager.WIPE_EXTERNAL_STORAGE)
        }
    }

    // ─────────────────────────────────────────────
    // SMS Alert
    // ─────────────────────────────────────────────

    private fun sendSmsAlert(type: IncidentType, lat: Double?, lng: Double?) {
        val trustedNumber = PrefsManager.trustedPhoneNumber
        if (trustedNumber.isBlank()) return

        val locationText = if (lat != null && lng != null) {
            "https://maps.google.com/?q=$lat,$lng"
        } else {
            "Location unavailable"
        }

        val message = buildString {
            appendLine("🚨 THIEF ALERT — ${type.displayName}")
            appendLine("Device: ${android.os.Build.MODEL}")
            appendLine("Time: ${java.text.SimpleDateFormat("dd/MM/yyyy HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date())}")
            appendLine("Location: $locationText")
            append("Photos uploading to your dashboard.")
        }

        try {
            val smsManager = if (android.os.Build.VERSION.SDK_INT >= 31) {
                getSystemService(android.telephony.SmsManager::class.java)
            } else {
                @Suppress("DEPRECATION")
                android.telephony.SmsManager.getDefault()
            }
            val parts = smsManager.divideMessage(message)
            smsManager.sendMultipartTextMessage(trustedNumber, null, parts, null, null)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    // ─────────────────────────────────────────────
    // Notification helpers
    // ─────────────────────────────────────────────

    private fun buildNotification(): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, ThiefProtectionApp.CHANNEL_GUARD)
            .setContentTitle("Guard Active")
            .setContentText("Thief protection is monitoring your device")
            .setSmallIcon(R.drawable.ic_shield)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun postAlertNotification(type: IncidentType, incidentId: Long) {
        val intent = Intent(this, MainActivity::class.java).apply {
            putExtra("incident_id", incidentId)
        }
        val pendingIntent = PendingIntent.getActivity(
            this, incidentId.toInt(),
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = NotificationCompat.Builder(this, ThiefProtectionApp.CHANNEL_ALERT)
            .setContentTitle("⚠️ ${type.displayName} Detected")
            .setContentText("Photos and location captured. Tap to view.")
            .setSmallIcon(R.drawable.ic_alert)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()

        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        nm.notify(incidentId.toInt(), notification)
    }

    // ─────────────────────────────────────────────
    // Lifecycle
    // ─────────────────────────────────────────────

    private fun acquireWakeLock() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ThiefProtection::GuardWakeLock")
        wakeLock.acquire(24 * 60 * 60 * 1000L) // 24 hours max
    }

    private fun registerDynamicReceivers() {
        registerReceiver(simChangeReceiver, IntentFilter("android.intent.action.SIM_STATE_CHANGED"))
        registerReceiver(powerReceiver, IntentFilter(Intent.ACTION_POWER_DISCONNECTED))
    }

    override fun onDestroy() {
        super.onDestroy()
        captureJob?.cancel()
        stopSiren()
        cameraManager.close()
        locationHelper.stop()
        if (wakeLock.isHeld) wakeLock.release()
        try {
            unregisterReceiver(simChangeReceiver)
            unregisterReceiver(powerReceiver)
        } catch (_: Exception) {}

        // Restart self if killed (not stopped by user)
        if (PrefsManager.isGuardEnabled) {
            val restartIntent = Intent(this, GuardService::class.java)
            startForegroundService(restartIntent)
        }
    }

    override fun onBind(intent: Intent): IBinder? {
        super.onBind(intent)
        return null
    }

    companion object {
        const val NOTIFICATION_ID = 1001
        const val EXTRA_COMMAND = "command"
        const val EXTRA_TRIGGER_TYPE = "trigger_type"
        const val CMD_TRIGGER_CAPTURE = "trigger_capture"
        const val CMD_FAILED_UNLOCK = "failed_unlock"
        const val CMD_LOCK_DEVICE = "lock_device"
        const val CMD_SOUND_SIREN = "sound_siren"
        const val CMD_STOP_SIREN = "stop_siren"
        const val CMD_WIPE_DEVICE = "wipe_device"
        const val CMD_STOP_SERVICE = "stop_service"

        fun start(context: Context) {
            val intent = Intent(context, GuardService::class.java)
            context.startForegroundService(intent)
        }

        fun sendCommand(context: Context, command: String, extras: Map<String, String> = emptyMap()) {
            val intent = Intent(context, GuardService::class.java).apply {
                putExtra(EXTRA_COMMAND, command)
                extras.forEach { (k, v) -> putExtra(k, v) }
            }
            context.startForegroundService(intent)
        }
    }
}
