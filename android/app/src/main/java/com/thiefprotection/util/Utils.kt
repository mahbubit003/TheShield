package com.thiefprotection.util

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.os.Looper
import android.util.Log
import com.google.android.gms.location.*
import com.thiefprotection.data.IncidentUploadDto
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.*
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

// ─────────────────────────────────────────────────────────────
// PrefsManager — encrypted shared preferences for all settings
// ─────────────────────────────────────────────────────────────

object PrefsManager {

    private lateinit var prefs: android.content.SharedPreferences

    fun init(context: Context) {
        // Use EncryptedSharedPreferences in production
        prefs = context.getSharedPreferences("guard_prefs", Context.MODE_PRIVATE)

        // Generate device ID on first launch
        if (prefs.getString("device_id", null) == null) {
            prefs.edit().putString("device_id", UUID.randomUUID().toString()).apply()
        }
    }

    // ── Guard Settings ──
    var isGuardEnabled: Boolean
        get() = prefs.getBoolean("guard_enabled", false)
        set(v) = prefs.edit().putBoolean("guard_enabled", v).apply()

    var failedUnlockThreshold: Int
        get() = prefs.getInt("failed_unlock_threshold", 3)
        set(v) = prefs.edit().putInt("failed_unlock_threshold", v).apply()

    var burstCount: Int
        get() = prefs.getInt("burst_count", 4)
        set(v) = prefs.edit().putInt("burst_count", v).apply()

    var chargerAlertEnabled: Boolean
        get() = prefs.getBoolean("charger_alert", true)
        set(v) = prefs.edit().putBoolean("charger_alert", v).apply()

    var smsAlertsEnabled: Boolean
        get() = prefs.getBoolean("sms_alerts", true)
        set(v) = prefs.edit().putBoolean("sms_alerts", v).apply()

    // ── Contact ──
    var trustedPhoneNumber: String
        get() = prefs.getString("trusted_number", "") ?: ""
        set(v) = prefs.edit().putString("trusted_number", v).apply()

    // ── Security ──
    var guardPin: String
        get() = prefs.getString("guard_pin", "") ?: ""
        set(v) = prefs.edit().putString("guard_pin", v).apply()

    var smsCommandCode: String
        get() = prefs.getString("sms_code", "GUARD") ?: "GUARD"
        set(v) = prefs.edit().putString("sms_code", v).apply()

    var isDeviceAdminActive: Boolean
        get() = prefs.getBoolean("admin_active", false)
        set(v) = prefs.edit().putBoolean("admin_active", v).apply()

    // ── SIM tracking ──
    var knownSimSerial: String
        get() = prefs.getString("known_sim", "") ?: ""
        set(v) = prefs.edit().putString("known_sim", v).apply()

    // ── Backend ──
    var backendUrl: String
        get() = prefs.getString("backend_url", "https://your-backend.com") ?: ""
        set(v) = prefs.edit().putString("backend_url", v).apply()

    var authToken: String
        get() = prefs.getString("auth_token", "") ?: ""
        set(v) = prefs.edit().putString("auth_token", v).apply()

    val deviceId: String
        get() = prefs.getString("device_id", UUID.randomUUID().toString()) ?: ""
}

// ─────────────────────────────────────────────────────────────
// LocationHelper — fused location provider wrapper
// ─────────────────────────────────────────────────────────────

class LocationHelper(private val context: Context) {

    private val fusedClient = LocationServices.getFusedLocationProviderClient(context)
    private var locationCallback: LocationCallback? = null

    @SuppressLint("MissingPermission")
    suspend fun getLastKnownLocation(): Location? = suspendCancellableCoroutine { cont ->
        try {
            fusedClient.lastLocation
                .addOnSuccessListener { location ->
                    if (cont.isActive) cont.resume(location)
                }
                .addOnFailureListener {
                    if (cont.isActive) cont.resume(null)
                }
        } catch (e: Exception) {
            Log.e("LocationHelper", "Failed to get location", e)
            if (cont.isActive) cont.resume(null)
        }
    }

    @SuppressLint("MissingPermission")
    fun startContinuousTracking(onLocation: (Location) -> Unit) {
        val request = LocationRequest.Builder(
            Priority.PRIORITY_HIGH_ACCURACY,
            30_000L // every 30 seconds
        ).build()

        locationCallback = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                result.lastLocation?.let { onLocation(it) }
            }
        }

        fusedClient.requestLocationUpdates(
            request,
            locationCallback!!,
            Looper.getMainLooper()
        )
    }

    fun stop() {
        locationCallback?.let { fusedClient.removeLocationUpdates(it) }
        locationCallback = null
    }
}

// ─────────────────────────────────────────────────────────────
// DTOs for API communication
// ─────────────────────────────────────────────────────────────

data class IncidentUploadDto(
    val type: String,
    val timestamp: Long,
    val latitude: Double?,
    val longitude: Double?,
    val photoUrls: List<String?>,
    val deviceId: String
)

data class IncidentResponseDto(
    val id: String,
    val message: String
)

data class PhotoUploadResponseDto(
    val url: String,
    val filename: String
)

data class LoginRequestDto(
    val email: String,
    val password: String
)

data class LoginResponseDto(
    val token: String,
    val expiresAt: String
)

data class RemoteCommandDto(
    val deviceId: String,
    val command: String,
    val payload: Map<String, String>? = null
)

// ─────────────────────────────────────────────────────────────
// ApiService — Retrofit interface
// ─────────────────────────────────────────────────────────────

interface ApiService {

    @POST("api/auth/login")
    suspend fun login(@Body request: LoginRequestDto): Response<LoginResponseDto>

    @POST("api/incidents")
    suspend fun uploadIncident(
        @Body incident: IncidentUploadDto
    ): Response<IncidentResponseDto>

    @Multipart
    @POST("api/incidents/photo")
    suspend fun uploadPhoto(
        @Part photo: MultipartBody.Part
    ): Response<PhotoUploadResponseDto>

    @GET("api/incidents")
    suspend fun getIncidents(): Response<List<IncidentResponseDto>>

    @POST("api/devices/command")
    suspend fun sendCommand(
        @Header("Authorization") token: String,
        @Body command: RemoteCommandDto
    ): Response<Unit>

    @PUT("api/devices/{deviceId}/fcm-token")
    suspend fun updateFcmToken(
        @Path("deviceId") deviceId: String,
        @Body body: Map<String, String>
    ): Response<Unit>
}

// ─────────────────────────────────────────────────────────────
// ApiClient — Retrofit singleton
// ─────────────────────────────────────────────────────────────

object ApiClient {

    val service: ApiService by lazy {
        val logging = HttpLoggingInterceptor().apply {
            level = HttpLoggingInterceptor.Level.BODY
        }

        val client = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .addInterceptor(logging)
            .addInterceptor { chain ->
                val token = PrefsManager.authToken
                val request = if (token.isNotBlank()) {
                    chain.request().newBuilder()
                        .addHeader("Authorization", "Bearer $token")
                        .addHeader("X-Device-Id", PrefsManager.deviceId)
                        .build()
                } else {
                    chain.request()
                }
                chain.proceed(request)
            }
            .build()

        Retrofit.Builder()
            .baseUrl(PrefsManager.backendUrl.trimEnd('/') + "/")
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(ApiService::class.java)
    }
}
