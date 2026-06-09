package com.thiefprotection.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.thiefprotection.data.Incident
import com.thiefprotection.data.UploadStatus
import com.thiefprotection.databinding.ActivitySetupBinding
import com.thiefprotection.databinding.ItemIncidentBinding
import com.thiefprotection.util.PrefsManager
import java.text.SimpleDateFormat
import java.util.*

// ─────────────────────────────────────────────────────────────
// SetupActivity — first-run and settings configuration
// ─────────────────────────────────────────────────────────────

class SetupActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySetupBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySetupBinding.inflate(layoutInflater)
        setContentView(binding.root)

        loadCurrentSettings()

        binding.btnSave.setOnClickListener { saveSettings() }
        binding.btnBack.setOnClickListener { finish() }
    }

    private fun loadCurrentSettings() {
        binding.etTrustedNumber.setText(PrefsManager.trustedPhoneNumber)
        binding.etBackendUrl.setText(PrefsManager.backendUrl)
        binding.etSmsCode.setText(PrefsManager.smsCommandCode)
        binding.sliderBurstCount.value = PrefsManager.burstCount.toFloat()
        binding.sliderFailedAttempts.value = PrefsManager.failedUnlockThreshold.toFloat()
        binding.switchChargerAlert.isChecked = PrefsManager.chargerAlertEnabled
        binding.switchSmsAlerts.isChecked = PrefsManager.smsAlertsEnabled
        binding.tvBurstCount.text = "Burst count: ${PrefsManager.burstCount} photos"
        binding.tvFailedAttempts.text = "Trigger after: ${PrefsManager.failedUnlockThreshold} failed attempts"

        binding.sliderBurstCount.addOnChangeListener { _, value, _ ->
            binding.tvBurstCount.text = "Burst count: ${value.toInt()} photos"
        }
        binding.sliderFailedAttempts.addOnChangeListener { _, value, _ ->
            binding.tvFailedAttempts.text = "Trigger after: ${value.toInt()} failed attempts"
        }
    }

    private fun saveSettings() {
        val trustedNumber = binding.etTrustedNumber.text.toString().trim()
        val pin = binding.etPin.text.toString().trim()
        val backendUrl = binding.etBackendUrl.text.toString().trim()
        val smsCode = binding.etSmsCode.text.toString().trim().uppercase()

        if (trustedNumber.isBlank()) {
            binding.etTrustedNumber.error = "Trusted phone number is required"
            return
        }

        if (pin.isNotBlank()) {
            if (pin.length < 4) {
                binding.etPin.error = "PIN must be at least 4 digits"
                return
            }
            PrefsManager.guardPin = pin
        }

        PrefsManager.trustedPhoneNumber = trustedNumber
        PrefsManager.backendUrl = backendUrl
        PrefsManager.smsCommandCode = smsCode.ifBlank { "GUARD" }
        PrefsManager.burstCount = binding.sliderBurstCount.value.toInt()
        PrefsManager.failedUnlockThreshold = binding.sliderFailedAttempts.value.toInt()
        PrefsManager.chargerAlertEnabled = binding.switchChargerAlert.isChecked
        PrefsManager.smsAlertsEnabled = binding.switchSmsAlerts.isChecked

        Toast.makeText(this, "Settings saved ✓", Toast.LENGTH_SHORT).show()
        finish()
    }
}

// ─────────────────────────────────────────────────────────────
// IncidentAdapter — RecyclerView adapter for incident list
// ─────────────────────────────────────────────────────────────

class IncidentAdapter(
    private val onClick: (Incident) -> Unit
) : ListAdapter<Incident, IncidentAdapter.ViewHolder>(DiffCallback) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemIncidentBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class ViewHolder(
        private val binding: ItemIncidentBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        private val dateFormat = SimpleDateFormat("dd MMM yyyy, HH:mm:ss", Locale.getDefault())

        fun bind(incident: Incident) {
            binding.tvIncidentType.text = incident.type.displayName
            binding.tvTimestamp.text = dateFormat.format(Date(incident.timestamp))
            binding.tvPhotoCount.text = "${incident.photoPaths.size} photo(s)"

            binding.tvLocation.text = if (incident.latitude != null && incident.longitude != null) {
                "%.4f, %.4f".format(incident.latitude, incident.longitude)
            } else {
                "Location unavailable"
            }

            val (uploadText, uploadColor) = when (incident.uploadStatus) {
                UploadStatus.UPLOADED -> "✓ Uploaded" to 0xFF2E7D32.toInt()
                UploadStatus.PENDING -> "⟳ Pending upload" to 0xFFE65100.toInt()
                UploadStatus.IN_PROGRESS -> "↑ Uploading..." to 0xFF1565C0.toInt()
                UploadStatus.FAILED -> "✗ Upload failed" to 0xFFB71C1C.toInt()
            }
            binding.tvUploadStatus.text = uploadText
            binding.tvUploadStatus.setTextColor(uploadColor)

            binding.root.setOnClickListener { onClick(incident) }
        }
    }

    companion object DiffCallback : DiffUtil.ItemCallback<Incident>() {
        override fun areItemsTheSame(old: Incident, new: Incident) = old.id == new.id
        override fun areContentsTheSame(old: Incident, new: Incident) = old == new
    }
}
