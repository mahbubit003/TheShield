package com.thiefprotection.service

import android.util.Log
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.thiefprotection.data.IncidentType
import com.thiefprotection.util.ApiClient
import com.thiefprotection.util.PrefsManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Handles incoming Firebase Cloud Messaging push notifications.
 * Remote commands arrive as data messages (not notification messages)
 * so they work even when the app is in the background/killed.
 *
 * Supported commands:
 *   - LOCK         → lock the device screen immediately
 *   - SIREN        → sound the alarm at max volume
 *   - STOP_SIREN   → stop the siren
 *   - LOCATE       → trigger capture + GPS ping
 *   - WIPE         → factory reset (last resort)
 */
class FcmService : FirebaseMessagingService() {

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        Log.d(TAG, "FCM received: ${message.data}")

        val command = message.data["command"] ?: return

        when (command.uppercase()) {
            "LOCK" -> GuardService.sendCommand(this, GuardService.CMD_LOCK_DEVICE)

            "SIREN" -> GuardService.sendCommand(this, GuardService.CMD_SOUND_SIREN)

            "STOP_SIREN" -> GuardService.sendCommand(this, GuardService.CMD_STOP_SIREN)

            "LOCATE" -> GuardService.sendCommand(
                this,
                GuardService.CMD_TRIGGER_CAPTURE,
                mapOf(GuardService.EXTRA_TRIGGER_TYPE to IncidentType.REMOTE_LOCATE.name)
            )

            "WIPE" -> {
                // Require confirmation payload for safety
                val confirm = message.data["confirm"]
                if (confirm == PrefsManager.deviceId) {
                    GuardService.sendCommand(this, GuardService.CMD_WIPE_DEVICE)
                } else {
                    Log.w(TAG, "WIPE command received but confirmation token mismatch — ignored")
                }
            }

            else -> Log.w(TAG, "Unknown FCM command: $command")
        }
    }

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        Log.d(TAG, "FCM token refreshed")

        // Push new token to backend
        CoroutineScope(Dispatchers.IO).launch {
            try {
                ApiClient.service.updateFcmToken(
                    deviceId = PrefsManager.deviceId,
                    body = mapOf("fcmToken" to token)
                )
            } catch (e: Exception) {
                Log.e(TAG, "Failed to update FCM token", e)
            }
        }
    }

    companion object {
        private const val TAG = "FcmService"
    }
}
