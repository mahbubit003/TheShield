package com.thiefprotection

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import com.thiefprotection.data.AppDatabase
import com.thiefprotection.data.IncidentRepository
import com.thiefprotection.util.PrefsManager

class ThiefProtectionApp : Application() {

    lateinit var database: AppDatabase
        private set

    lateinit var incidentRepository: IncidentRepository
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this

        database = AppDatabase.getInstance(this)
        incidentRepository = IncidentRepository(database.incidentDao(), this)

        PrefsManager.init(this)
        createNotificationChannels()
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)

            // Guard service channel (persistent, low priority)
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_GUARD,
                    "Guard Service",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Thief protection is active"
                    setShowBadge(false)
                }
            )

            // Incident alert channel (high priority)
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ALERT,
                    "Security Alerts",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Triggered when suspicious activity is detected"
                    enableVibration(true)
                    enableLights(true)
                }
            )

            // Remote command channel
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_COMMAND,
                    "Remote Commands",
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = "Incoming remote control commands"
                }
            )
        }
    }

    companion object {
        lateinit var instance: ThiefProtectionApp
            private set

        const val CHANNEL_GUARD = "guard_service"
        const val CHANNEL_ALERT = "security_alert"
        const val CHANNEL_COMMAND = "remote_command"
    }
}
