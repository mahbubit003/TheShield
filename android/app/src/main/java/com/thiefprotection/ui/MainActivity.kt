package com.thiefprotection.ui

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.thiefprotection.R
import com.thiefprotection.ThiefProtectionApp
import com.thiefprotection.databinding.ActivityMainBinding
import com.thiefprotection.receiver.DeviceAdminReceiver
import com.thiefprotection.service.GuardService
import com.thiefprotection.util.PrefsManager
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var incidentAdapter: IncidentAdapter
    private lateinit var devicePolicyManager: DevicePolicyManager
    private lateinit var adminComponent: ComponentName

    private val adminLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val active = devicePolicyManager.isAdminActive(adminComponent)
        updateAdminStatus(active)
        if (active) Toast.makeText(this, "Device admin activated ✓", Toast.LENGTH_SHORT).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        devicePolicyManager = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        adminComponent = ComponentName(this, DeviceAdminReceiver::class.java)

        setupUI()
        observeIncidents()
        checkFirstRun()
    }

    private fun setupUI() {
        // Guard toggle
        binding.switchGuard.isChecked = PrefsManager.isGuardEnabled
        binding.switchGuard.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked && !validateSetup()) {
                binding.switchGuard.isChecked = false
                return@setOnCheckedChangeListener
            }
            PrefsManager.isGuardEnabled = isChecked
            if (isChecked) {
                GuardService.start(this)
                showGuardStatus(true)
            } else {
                GuardService.sendCommand(this, GuardService.CMD_STOP_SERVICE)
                showGuardStatus(false)
            }
        }

        // Device admin button
        binding.btnActivateAdmin.setOnClickListener { requestDeviceAdmin() }
        updateAdminStatus(devicePolicyManager.isAdminActive(adminComponent))

        // Settings button
        binding.btnSettings.setOnClickListener {
            startActivity(Intent(this, SetupActivity::class.java))
        }

        // Incident list
        incidentAdapter = IncidentAdapter { incident ->
            val intent = Intent(this, IncidentDetailActivity::class.java)
            intent.putExtra("incident_id", incident.id)
            startActivity(intent)
        }
        binding.recyclerIncidents.apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = incidentAdapter
        }

        // Remote commands card
        binding.btnLockDevice.setOnClickListener {
            GuardService.sendCommand(this, GuardService.CMD_LOCK_DEVICE)
        }
        binding.btnSoundSiren.setOnClickListener {
            GuardService.sendCommand(this, GuardService.CMD_SOUND_SIREN)
        }
        binding.btnStopSiren.setOnClickListener {
            GuardService.sendCommand(this, GuardService.CMD_STOP_SIREN)
        }
        binding.btnWipeDevice.setOnClickListener {
            showWipeConfirmationDialog()
        }
    }

    private fun observeIncidents() {
        val repo = (application as ThiefProtectionApp).incidentRepository
        lifecycleScope.launch {
            repo.allIncidents.collectLatest { incidents ->
                incidentAdapter.submitList(incidents)
                binding.tvIncidentCount.text = "${incidents.size} incident(s) recorded"
                binding.layoutEmptyState.visibility =
                    if (incidents.isEmpty()) View.VISIBLE else View.GONE
            }
        }
    }

    private fun validateSetup(): Boolean {
        if (PrefsManager.trustedPhoneNumber.isBlank()) {
            Toast.makeText(this, "Please set a trusted phone number first", Toast.LENGTH_LONG).show()
            startActivity(Intent(this, SetupActivity::class.java))
            return false
        }
        if (PrefsManager.guardPin.isBlank()) {
            Toast.makeText(this, "Please set a PIN first", Toast.LENGTH_LONG).show()
            startActivity(Intent(this, SetupActivity::class.java))
            return false
        }
        return true
    }

    private fun requestDeviceAdmin() {
        val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
            putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, adminComponent)
            putExtra(
                DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                "Device admin is required for remote lock, siren, and wipe commands."
            )
        }
        adminLauncher.launch(intent)
    }

    private fun updateAdminStatus(active: Boolean) {
        if (active) {
            binding.btnActivateAdmin.text = "Device Admin: Active ✓"
            binding.btnActivateAdmin.isEnabled = false
            binding.tvAdminWarning.visibility = View.GONE
        } else {
            binding.btnActivateAdmin.text = "Activate Device Admin"
            binding.btnActivateAdmin.isEnabled = true
            binding.tvAdminWarning.visibility = View.VISIBLE
        }
    }

    private fun showGuardStatus(active: Boolean) {
        binding.tvGuardStatus.text = if (active) "🛡 Guard is Active" else "🔓 Guard is Off"
        binding.tvGuardStatus.setTextColor(
            getColor(if (active) R.color.status_active else R.color.status_inactive)
        )
    }

    private fun showWipeConfirmationDialog() {
        AlertDialog.Builder(this)
            .setTitle("⚠️ Remote Wipe")
            .setMessage("This will FACTORY RESET the device. All data will be permanently erased. This cannot be undone.\n\nAre you sure?")
            .setPositiveButton("WIPE NOW") { _, _ ->
                GuardService.sendCommand(this, GuardService.CMD_WIPE_DEVICE)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun checkFirstRun() {
        if (PrefsManager.guardPin.isBlank()) {
            startActivity(Intent(this, SetupActivity::class.java))
        }
    }

    override fun onResume() {
        super.onResume()
        updateAdminStatus(devicePolicyManager.isAdminActive(adminComponent))
        showGuardStatus(PrefsManager.isGuardEnabled)
    }
}
