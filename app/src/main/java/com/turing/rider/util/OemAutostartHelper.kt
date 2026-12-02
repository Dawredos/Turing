package com.turing.rider.util

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

/**
 * Pembuka layar "Mulai otomatis" / "Aplikasi tidur" milik pabrikan agresif.
 *
 * Aktivitas internal OEM tidak resmi dan berbeda tiap versi OS, jadi tiap kandidat dicoba satu per satu lewat
 * startActivity (tanpa resolveActivity, supaya tidak butuh <queries> di Android 11+). Jika semuanya gagal,
 * dibuka Detail Aplikasi. Status autostart TIDAK bisa dibaca aplikasi, sehingga "sudah diatur" hanya penanda
 * bahwa pengguna sudah membuka layarnya ([isMarkedDone]).
 */
object OemAutostartHelper {

    private const val PREFS = "myturing_permission"
    private const val KEY_DONE = "oem_autostart_done"

    enum class Oem { XIAOMI, OPPO, VIVO, SAMSUNG, OTHER }

    fun detect(): Oem {
        val m = (Build.MANUFACTURER + " " + Build.BRAND).lowercase()
        return when {
            "xiaomi" in m || "redmi" in m || "poco" in m -> Oem.XIAOMI
            "oppo" in m || "realme" in m || "oneplus" in m -> Oem.OPPO
            "vivo" in m || "iqoo" in m -> Oem.VIVO
            "samsung" in m -> Oem.SAMSUNG
            else -> Oem.OTHER
        }
    }

    /** true untuk pabrikan yang membunuh aplikasi latar secara agresif. */
    fun isStrictOem(): Boolean = detect() != Oem.OTHER

    fun isMarkedDone(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_DONE, false)

    private fun markDone(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_DONE, true).apply()
    }

    private fun candidates(): List<ComponentName> = when (detect()) {
        Oem.XIAOMI -> listOf(
            ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")
        )
        Oem.OPPO -> listOf(
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"),
            ComponentName("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity")
        )
        Oem.VIVO -> listOf(
            ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
            ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity")
        )
        Oem.SAMSUNG -> listOf(
            ComponentName("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity"),
            ComponentName("com.samsung.android.lool", "com.samsung.android.sm.ui.battery.BatteryActivity")
        )
        Oem.OTHER -> emptyList()
    }

    /** @return false hanya bila bahkan Detail Aplikasi tidak bisa dibuka. */
    fun openAutostartSettings(context: Context): Boolean {
        for (cn in candidates()) {
            try {
                context.startActivity(Intent().setComponent(cn).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                markDone(context)
                return true
            } catch (_: ActivityNotFoundException) {
            } catch (_: SecurityException) {
            }
        }
        markDone(context)
        return openAppDetails(context)
    }

    fun openAppDetails(context: Context): Boolean = try {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        true
    } catch (_: ActivityNotFoundException) {
        false
    }
}
