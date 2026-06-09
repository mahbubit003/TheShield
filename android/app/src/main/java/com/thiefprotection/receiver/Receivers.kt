package com.thiefprotection.receiver

import android.app.admin.DeviceAdminReceiver
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telephony.TelephonyManager
import android.util.Log
import com.thiefprotection.data.IncidentType
import com.thiefprotection.service.GuardService
import com.thiefprotection.util.PrefsManager

// ─────────────────────────────────────────────────────────────
// BootReceiver — restart GuardService after device reboot
// ─────────────────────────────────────────────────────────────
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == "android.intent.action.QUICKBOOT_POWERON" ||
            action == "com.htc.intent.action.QUICKBOOT_POWERON"
        ) {
            if (PrefsManager.isGuardEnabled) {
                Log.d("BootReceiver", "Device booted — starting GuardService")
                GuardService.start(context)

                // Check SIM on boot (catches SIM swap while phone was off)
                val savedSimSerial = PrefsManager.knownSimSerial
                val currentSim = getCurrentSimSerial(context)
                if (savedSimSerial.isNotBlank() &&
                    currentSim != null &&
                    currentSim != savedSimSerial
                ) {
                    Log.w("BootReceiver", "SIM changed on boot! Triggering alert.")
                    GuardService.sendCommand(
                        context,
                        GuardService.CMD_TRIGGER_CAPTURE,
                        mapOf(GuardService.EXTRA_TRIGGER_TYPE to IncidentType.SIM_CHANGED.name)
                    )
                }
                currentSim?.let { PrefsManager.knownSimSerial = it }
            }
        }
    }

    private fun getCurrentSimSerial(context: Context): String? = try {
        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
        @Suppress("HardwareIds")
        tm.simSerialNumber
    } catch (_: SecurityException) { null }
}

// ─────────────────────────────────────────────────────────────
// ShutdownReceiver — capture attempt on shutdown/restart
// ─────────────────────────────────────────────────────────────
class ShutdownReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action == Intent.ACTION_SHUTDOWN ||
            action == "android.intent.action.QUICKBOOT_POWEROFF"
        ) {
            if (PrefsManager.isGuardEnabled) {
                Log.d("ShutdownReceiver", "Shutdown detected — attempting capture")
                // Best-effort capture — save locally, upload on next boot
                GuardService.sendCommand(
                    context,
                    GuardService.CMD_TRIGGER_CAPTURE,
                    mapOf(GuardService.EXTRA_TRIGGER_TYPE to IncidentType.SHUTDOWN_ATTEMPT.name)
                )
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────
// SimChangeReceiver — detect SIM card swapped at runtime
// ─────────────────────────────────────────────────────────────
class SimChangeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != "android.intent.action.SIM_STATE_CHANGED") return
        if (!PrefsManager.isGuardEnabled) return

        val simState = intent.getStringExtra("ss") ?: return
        // SIM_STATE_READY means a new SIM just finished loading
        if (simState != TelephonyManager.SIM_STATE_READY.toString() &&
            simState != "READY"
        ) return

        val savedSerial = PrefsManager.knownSimSerial
        val currentSerial = try {
            val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
            @Suppress("HardwareIds")
            tm.simSerialNumber
        } catch (_: SecurityException) { return }

        if (currentSerial == null) return

        if (savedSerial.isBlank()) {
            // First time — just save
            PrefsManager.knownSimSerial = currentSerial
            return
        }

        if (currentSerial != savedSerial) {
            Log.w("SimChangeReceiver", "SIM card changed — triggering alert")
            PrefsManager.knownSimSerial = currentSerial
            GuardService.sendCommand(
                context,
                GuardService.CMD_TRIGGER_CAPTURE,
                mapOf(GuardService.EXTRA_TRIGGER_TYPE to IncidentType.SIM_CHANGED.name)
            )
        }
    }
}

// ─────────────────────────────────────────────────────────────
// PowerReceiver — charger unplugged while guard is active
// ─────────────────────────────────────────────────────────────
class PowerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_POWER_DISCONNECTED) return
        if (!PrefsManager.isGuardEnabled) return
        if (!PrefsManager.chargerAlertEnabled) return

        Log.d("PowerReceiver", "Charger unplugged — triggering alert")
        GuardService.sendCommand(
            context,
            GuardService.CMD_TRIGGER_CAPTURE,
            mapOf(GuardService.EXTRA_TRIGGER_TYPE to IncidentType.CHARGER_UNPLUGGED.name)
        )
    }
}

// ─────────────────────────────────────────────────────────────
// SmsReceiver — listen for remote command SMS
// ─────────────────────────────────────────────────────────────
class SmsReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != "android.provider.Telephony.SMS_RECEIVED") return
        if (!PrefsManager.isGuardEnabled) return

        val pdus = intent.extras?.get("pdus") as? Array<*> ?: return
        val format = intent.getStringExtra("format") ?: "3gpp"

        for (pdu in pdus) {
            val message = if (android.os.Build.VERSION.SDK_INT >= 23) {
                android.telephony.SmsMessage.createFromPdu(pdu as ByteArray, format)
            } else {
                @Suppress("DEPRECATION")
                android.telephony.SmsMessage.createFromPdu(pdu as ByteArray)
            }

            val sender = message.originatingAddress ?: continue
            val body = message.messageBody ?: continue

            // Only accept commands from the trusted number
            val trustedNumber = PrefsManager.trustedPhoneNumber
            if (!sender.endsWith(trustedNumber.takeLast(8))) continue

            val commandCode = PrefsManager.smsCommandCode
            when {
                body.contains("$commandCode LOCK") -> {
                    GuardService.sendCommand(context, GuardService.CMD_LOCK_DEVICE)
                    abortBroadcast()
                }
                body.contains("$commandCode SIREN") -> {
                    GuardService.sendCommand(context, GuardService.CMD_SOUND_SIREN)
                    abortBroadcast()
                }
                body.contains("$commandCode LOCATE") -> {
                    GuardService.sendCommand(
                        context,
                        GuardService.CMD_TRIGGER_CAPTURE,
                        mapOf(GuardService.EXTRA_TRIGGER_TYPE to IncidentType.REMOTE_LOCATE.name)
                    )
                    abortBroadcast()
                }
                body.contains("$commandCode WIPE") -> {
                    GuardService.sendCommand(context, GuardService.CMD_WIPE_DEVICE)
                    abortBroadcast()
                }
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────
// DeviceAdminReceiver — handles device admin events
// ─────────────────────────────────────────────────────────────
class DeviceAdminReceiver : DeviceAdminReceiver() {
    override fun onEnabled(context: Context, intent: Intent) {
        Log.i("DeviceAdmin", "Device admin enabled")
        PrefsManager.isDeviceAdminActive = true
    }

    override fun onDisabled(context: Context, intent: Intent) {
        Log.w("DeviceAdmin", "Device admin disabled")
        PrefsManager.isDeviceAdminActive = false
    }

    override fun onPasswordFailed(context: Context, intent: Intent) {
        Log.w("DeviceAdmin", "Password attempt failed")
        GuardService.sendCommand(context, GuardService.CMD_FAILED_UNLOCK)
    }
}
