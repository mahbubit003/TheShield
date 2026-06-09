package com.thiefprotection.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.ImageView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import coil.load
import com.thiefprotection.R
import com.thiefprotection.ThiefProtectionApp
import com.thiefprotection.data.Incident
import com.thiefprotection.data.UploadStatus
import com.thiefprotection.databinding.ActivityIncidentDetailBinding
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

class IncidentDetailActivity : AppCompatActivity() {

    private lateinit var binding: ActivityIncidentDetailBinding
    private var incident: Incident? = null
    private val dateFormat = SimpleDateFormat("dd MMM yyyy · HH:mm:ss", Locale.getDefault())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityIncidentDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val incidentId = intent.getLongExtra("incident_id", -1L)
        if (incidentId == -1L) { finish(); return }

        binding.btnBack.setOnClickListener { finish() }

        lifecycleScope.launch {
            val repo = (application as ThiefProtectionApp).incidentRepository
            incident = repo.getById(incidentId)
            incident?.let { bindIncident(it) } ?: finish()
        }
    }

    private fun bindIncident(inc: Incident) {
        // Type + icon
        val icon = when (inc.type) {
            com.thiefprotection.data.IncidentType.FAILED_UNLOCK    -> "🔓"
            com.thiefprotection.data.IncidentType.SIM_CHANGED       -> "📶"
            com.thiefprotection.data.IncidentType.CHARGER_UNPLUGGED -> "🔌"
            com.thiefprotection.data.IncidentType.SHUTDOWN_ATTEMPT  -> "⏻"
            com.thiefprotection.data.IncidentType.REMOTE_LOCATE     -> "📍"
            else -> "⚠️"
        }
        binding.tvIncidentType.text = "$icon ${inc.type.displayName}"
        binding.tvTimestamp.text = dateFormat.format(Date(inc.timestamp))

        // Upload status
        val (statusText, statusColor) = when (inc.uploadStatus) {
            UploadStatus.UPLOADED    -> "✓ Uploaded to dashboard" to getColor(R.color.success_green)
            UploadStatus.PENDING     -> "⟳ Pending upload"        to getColor(R.color.status_pending)
            UploadStatus.IN_PROGRESS -> "↑ Uploading…"            to getColor(R.color.status_uploading)
            UploadStatus.FAILED      -> "✗ Upload failed"         to getColor(R.color.alert_red)
        }
        binding.tvUploadStatus.text = statusText
        binding.tvUploadStatus.setTextColor(statusColor)

        // Location
        if (inc.latitude != null && inc.longitude != null) {
            binding.tvCoordinates.text = "%.6f° N, %.6f° E".format(inc.latitude, inc.longitude)
            binding.btnOpenMaps.visibility = View.VISIBLE
            binding.btnOpenMaps.setOnClickListener {
                val uri = Uri.parse("https://maps.google.com/?q=${inc.latitude},${inc.longitude}")
                startActivity(Intent(Intent.ACTION_VIEW, uri))
            }
        } else {
            binding.tvCoordinates.text = "Location unavailable"
            binding.btnOpenMaps.visibility = View.GONE
        }

        // Photos
        val photos = inc.photoPaths
        binding.tvPhotoCount.text = "PHOTOS (${photos.size})"

        if (photos.isEmpty()) {
            binding.tvNoPhotos.visibility = View.VISIBLE
            binding.layoutPhotos.visibility = View.GONE
        } else {
            binding.tvNoPhotos.visibility = View.GONE
            binding.layoutPhotos.visibility = View.VISIBLE
            photos.forEachIndexed { index, path ->
                val imageView = ImageView(this).apply {
                    layoutParams = android.widget.LinearLayout.LayoutParams(160.dpToPx(), android.widget.LinearLayout.LayoutParams.MATCH_PARENT).apply {
                        marginEnd = 8.dpToPx()
                    }
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    setBackgroundColor(getColor(R.color.surface_variant))
                    // Use coil to load from local file path
                    load(File(path)) {
                        crossfade(true)
                        placeholder(android.R.drawable.ic_menu_gallery)
                        error(android.R.drawable.ic_menu_gallery)
                    }
                    // Tap to view full screen
                    setOnClickListener { showFullScreenPhoto(path) }
                    contentDescription = "Incident photo ${index + 1}"
                }
                binding.layoutPhotos.addView(imageView)
            }
        }

        // Delete
        binding.btnDelete.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Delete Incident")
                .setMessage("This will permanently delete this incident and all its photos.")
                .setPositiveButton("Delete") { _, _ ->
                    lifecycleScope.launch {
                        val repo = (application as ThiefProtectionApp).incidentRepository
                        repo.delete(inc)
                        finish()
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun showFullScreenPhoto(path: String) {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.fromFile(File(path)), "image/jpeg")
            flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
        }
        startActivity(Intent.createChooser(intent, "View Photo"))
    }

    private fun Int.dpToPx(): Int =
        (this * resources.displayMetrics.density).toInt()
}
