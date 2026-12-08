package com.turing.rider.ui.settings

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.turing.rider.R
import com.turing.rider.data.TuringDatabase
import com.turing.rider.databinding.ActivitySettingsBinding
import com.turing.rider.ui.common.BackgroundSetupDialog
import com.turing.rider.util.AppSettings
import com.turing.rider.util.BackgroundLocationPermission
import com.turing.rider.util.BatteryOptimizationHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Layar Pengaturan: pilihan aplikasi, notifikasi, izin latar belakang, hapus data, dan info versi. */
class SettingsActivity : AppCompatActivity() {

    private lateinit var b: ActivitySettingsBinding

    private val backgroundLocationLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            renderStatus()
            Snackbar.make(
                b.root, if (granted) R.string.bg_loc_granted_info else R.string.bg_loc_denied_info, Snackbar.LENGTH_LONG
            ).show()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        b = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(b.root)

        ViewCompat.setOnApplyWindowInsetsListener(b.root) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }

        b.toolbar.setNavigationOnClickListener { finish() }
        bindSwitches()
        bindTracking()
        bindData()
        b.tvSetVersion.text = getString(R.string.set_version_fmt, versionName())
    }

    override fun onResume() {
        super.onResume()
        renderStatus() // kembali dari halaman pengaturan sistem: segarkan status izin
    }

    private fun bindSwitches() {
        b.swKeepScreen.isChecked = AppSettings.keepScreenOn(this)
        b.swKeepScreen.setOnCheckedChangeListener { _, on -> AppSettings.setKeepScreenOn(this, on) }
        b.rowKeepScreen.setOnClickListener { b.swKeepScreen.toggle() }

        b.swChatNotif.isChecked = AppSettings.chatNotifications(this)
        b.swChatNotif.setOnCheckedChangeListener { _, on -> AppSettings.setChatNotifications(this, on) }
        b.rowChatNotif.setOnClickListener { b.swChatNotif.toggle() }

        b.swLiveAlerts.isChecked = AppSettings.liveAlerts(this)
        b.swLiveAlerts.setOnCheckedChangeListener { _, on ->
            AppSettings.setLiveAlerts(this, on)
            if (on) com.turing.rider.service.AlertService.startIfEnabled(this)
            else com.turing.rider.service.AlertService.stop(this)
            com.turing.rider.push.PushRegistrar.sync(this)
        }
        b.rowLiveAlerts.setOnClickListener { b.swLiveAlerts.toggle() }

        b.swRainAlerts.isChecked = AppSettings.rainAlerts(this)
        b.swRainAlerts.setOnCheckedChangeListener { _, on -> AppSettings.setRainAlerts(this, on) }
        b.rowRainAlerts.setOnClickListener { b.swRainAlerts.toggle() }

        b.rowSystemNotif.setOnClickListener {
            val i = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            openOrFallback(i)
        }
    }

    private fun bindTracking() {
        b.rowBgLoc.setOnClickListener {
            if (!BackgroundLocationPermission.isApplicable() || BackgroundLocationPermission.isGranted(this)) {
                openAppInfo()
                return@setOnClickListener
            }
            if (!BackgroundLocationPermission.hasFine(this)) {
                Snackbar.make(b.root, R.string.map_permission_needed, Snackbar.LENGTH_LONG).show()
                return@setOnClickListener
            }
            BackgroundLocationPermission.showRationale(this) {
                backgroundLocationLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            }
        }
        b.rowBattery.setOnClickListener {
            if (!BatteryOptimizationHelper.requestIgnore(this)) {
                Snackbar.make(b.root, R.string.profile_bg_battery_failed, Snackbar.LENGTH_LONG).show()
            }
        }
        b.rowChecklist.setOnClickListener { BackgroundSetupDialog.show(supportFragmentManager) }
        b.rowAppInfo.setOnClickListener { openAppInfo() }
    }

    private fun bindData() {
        b.rowClearTrips.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.set_clear_trips_title)
                .setMessage(R.string.set_clear_trips_msg)
                .setNegativeButton(R.string.set_cancel, null)
                .setPositiveButton(R.string.set_clear_trips_confirm) { _, _ ->
                    lifecycleScope.launch {
                        withContext(Dispatchers.IO) { TuringDatabase.get(applicationContext).tripDao().clear() }
                        Snackbar.make(b.root, R.string.set_clear_trips_done, Snackbar.LENGTH_SHORT).show()
                    }
                }
                .show()
        }
    }

    private fun renderStatus() {
        val granted = BackgroundLocationPermission.isGranted(this)
        b.tvSetBgLoc.setText(
            when {
                !BackgroundLocationPermission.isApplicable() -> R.string.profile_bg_loc_na
                granted -> R.string.profile_bg_loc_granted
                else -> R.string.profile_bg_loc_denied
            }
        )
        b.tvSetBattery.setText(
            if (BatteryOptimizationHelper.isIgnoring(this)) R.string.profile_bg_battery_ok else R.string.profile_bg_battery_on
        )
    }

    private fun openAppInfo() {
        openOrFallback(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).setData(Uri.fromParts("package", packageName, null))
        )
    }

    private fun openOrFallback(intent: Intent) {
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Snackbar.make(b.root, R.string.set_open_failed, Snackbar.LENGTH_LONG).show()
        }
    }

    @Suppress("DEPRECATION")
    private fun versionName(): String = try {
        val info = if (Build.VERSION.SDK_INT >= 33) {
            packageManager.getPackageInfo(packageName, android.content.pm.PackageManager.PackageInfoFlags.of(0))
        } else {
            packageManager.getPackageInfo(packageName, 0)
        }
        info.versionName ?: "-"
    } catch (_: Exception) {
        "-"
    }
}
