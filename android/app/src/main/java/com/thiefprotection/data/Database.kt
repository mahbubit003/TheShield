package com.thiefprotection.data

import android.content.Context
import androidx.room.*
import androidx.work.*
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.flow.Flow
import java.util.concurrent.TimeUnit

// ─────────────────────────────────────────────────────────────
// Enums
// ─────────────────────────────────────────────────────────────

enum class IncidentType(val displayName: String) {
    FAILED_UNLOCK("Failed Unlock"),
    SIM_CHANGED("SIM Card Changed"),
    CHARGER_UNPLUGGED("Charger Unplugged"),
    SHUTDOWN_ATTEMPT("Shutdown Attempt"),
    REMOTE_LOCATE("Remote Location Request"),
    UNKNOWN("Unknown Event")
}

enum class UploadStatus {
    PENDING, IN_PROGRESS, UPLOADED, FAILED
}

// ─────────────────────────────────────────────────────────────
// Type Converters
// ─────────────────────────────────────────────────────────────

class Converters {
    private val gson = Gson()

    @TypeConverter
    fun fromStringList(value: List<String>): String = gson.toJson(value)

    @TypeConverter
    fun toStringList(value: String): List<String> {
        val type = object : TypeToken<List<String>>() {}.type
        return gson.fromJson(value, type) ?: emptyList()
    }

    @TypeConverter
    fun fromIncidentType(value: IncidentType): String = value.name

    @TypeConverter
    fun toIncidentType(value: String): IncidentType =
        IncidentType.values().firstOrNull { it.name == value } ?: IncidentType.UNKNOWN

    @TypeConverter
    fun fromUploadStatus(value: UploadStatus): String = value.name

    @TypeConverter
    fun toUploadStatus(value: String): UploadStatus =
        UploadStatus.values().firstOrNull { it.name == value } ?: UploadStatus.PENDING
}

// ─────────────────────────────────────────────────────────────
// Entity
// ─────────────────────────────────────────────────────────────

@Entity(tableName = "incidents")
data class Incident(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,

    val type: IncidentType,
    val timestamp: Long = System.currentTimeMillis(),

    val latitude: Double? = null,
    val longitude: Double? = null,

    val photoPaths: List<String> = emptyList(),
    val uploadStatus: UploadStatus = UploadStatus.PENDING,

    val remoteIncidentId: String? = null, // ID returned by backend after upload
    val uploadAttempts: Int = 0,
    val lastUploadAttempt: Long? = null,
    val notes: String? = null
)

// ─────────────────────────────────────────────────────────────
// DAO
// ─────────────────────────────────────────────────────────────

@Dao
interface IncidentDao {

    @Insert
    suspend fun insert(incident: Incident): Long

    @Update
    suspend fun update(incident: Incident)

    @Delete
    suspend fun delete(incident: Incident)

    @Query("SELECT * FROM incidents ORDER BY timestamp DESC")
    fun getAllIncidentsFlow(): Flow<List<Incident>>

    @Query("SELECT * FROM incidents ORDER BY timestamp DESC")
    suspend fun getAllIncidents(): List<Incident>

    @Query("SELECT * FROM incidents WHERE id = :id")
    suspend fun getById(id: Long): Incident?

    @Query("SELECT * FROM incidents WHERE uploadStatus = 'PENDING' OR uploadStatus = 'FAILED'")
    suspend fun getPendingUploads(): List<Incident>

    @Query("UPDATE incidents SET photoPaths = :photoPaths WHERE id = :id")
    suspend fun updatePhotoPaths(id: Long, photoPaths: List<String>)

    @Query("UPDATE incidents SET uploadStatus = :status, remoteIncidentId = :remoteId WHERE id = :id")
    suspend fun updateUploadStatus(id: Long, status: UploadStatus, remoteId: String? = null)

    @Query("UPDATE incidents SET uploadAttempts = uploadAttempts + 1, lastUploadAttempt = :time WHERE id = :id")
    suspend fun incrementUploadAttempt(id: Long, time: Long = System.currentTimeMillis())

    @Query("SELECT COUNT(*) FROM incidents")
    suspend fun getTotalCount(): Int

    @Query("SELECT COUNT(*) FROM incidents WHERE uploadStatus = 'PENDING' OR uploadStatus = 'FAILED'")
    suspend fun getPendingCount(): Int
}

// ─────────────────────────────────────────────────────────────
// Database
// ─────────────────────────────────────────────────────────────

@Database(
    entities = [Incident::class],
    version = 1,
    exportSchema = false
)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {

    abstract fun incidentDao(): IncidentDao

    companion object {
        @Volatile private var instance: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase {
            return instance ?: synchronized(this) {
                Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "thief_protection.db"
                )
                    .fallbackToDestructiveMigration()
                    .build()
                    .also { instance = it }
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────
// Repository
// ─────────────────────────────────────────────────────────────

class IncidentRepository(
    private val dao: IncidentDao,
    private val context: Context
) {
    val allIncidents: Flow<List<Incident>> = dao.getAllIncidentsFlow()

    suspend fun createIncident(
        type: IncidentType,
        latitude: Double? = null,
        longitude: Double? = null
    ): Long = dao.insert(
        Incident(
            type = type,
            latitude = latitude,
            longitude = longitude
        )
    )

    suspend fun updateIncidentPhotos(incidentId: Long, paths: List<String>) {
        dao.updatePhotoPaths(incidentId, paths)
    }

    suspend fun getById(id: Long): Incident? = dao.getById(id)

    suspend fun getAllIncidents(): List<Incident> = dao.getAllIncidents()

    suspend fun getPendingUploads(): List<Incident> = dao.getPendingUploads()

    suspend fun markUploaded(id: Long, remoteId: String) {
        dao.updateUploadStatus(id, UploadStatus.UPLOADED, remoteId)
    }

    suspend fun markUploadFailed(id: Long) {
        dao.incrementUploadAttempt(id)
        dao.updateUploadStatus(id, UploadStatus.FAILED)
    }

    suspend fun delete(incident: Incident) {
        dao.delete(incident)
        // Delete local photos
        incident.photoPaths.forEach { path ->
            try { java.io.File(path).delete() } catch (_: Exception) {}
        }
    }

    /**
     * Schedules an upload WorkManager job with exponential backoff.
     * Requires network connectivity to run.
     */
    fun scheduleUpload(incidentId: Long) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val workRequest = OneTimeWorkRequestBuilder<UploadWorker>()
            .setConstraints(constraints)
            .setInputData(workDataOf("incident_id" to incidentId))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .addTag("upload_$incidentId")
            .build()

        WorkManager.getInstance(context).enqueue(workRequest)
    }
}

// ─────────────────────────────────────────────────────────────
// Upload Worker
// ─────────────────────────────────────────────────────────────

class UploadWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val incidentId = inputData.getLong("incident_id", -1L)
        if (incidentId == -1L) return Result.failure()

        val app = applicationContext as com.thiefprotection.ThiefProtectionApp
        val repository = app.incidentRepository
        val incident = repository.getById(incidentId) ?: return Result.failure()

        return try {
            val apiService = com.thiefprotection.util.ApiClient.service

            // Upload photos first
            val photoUrls = incident.photoPaths.mapNotNull { path ->
                val file = java.io.File(path)
                if (!file.exists()) return@mapNotNull null

                val requestBody = okhttp3.RequestBody.create(
                    okhttp3.MediaType.parse("image/jpeg"),
                    file
                )
                val part = okhttp3.MultipartBody.Part.createFormData(
                    "photo", file.name, requestBody
                )
                val response = apiService.uploadPhoto(part)
                if (response.isSuccessful) response.body()?.url else null
            }

            // Submit incident to backend
            val dto = com.thiefprotection.util.IncidentUploadDto(
                type = incident.type.name,
                timestamp = incident.timestamp,
                latitude = incident.latitude,
                longitude = incident.longitude,
                photoUrls = photoUrls,
                deviceId = com.thiefprotection.util.PrefsManager.deviceId
            )

            val response = apiService.uploadIncident(dto)
            if (response.isSuccessful) {
                val remoteId = response.body()?.id ?: ""
                repository.markUploaded(incidentId, remoteId)
                Result.success()
            } else {
                repository.markUploadFailed(incidentId)
                if (runAttemptCount < 3) Result.retry() else Result.failure()
            }
        } catch (e: Exception) {
            repository.markUploadFailed(incidentId)
            if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
    }
}
