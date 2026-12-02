package com.turing.rider.util

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Uri
import android.provider.Settings

/**
 * Hemat Data (Data Saver) bisa memblokir data latar belakang aplikasi: Firebase dan WebRTC putus saat layar mati.
 * Status ENABLED berarti pembatasan aktif DAN aplikasi ini belum dikecualikan; WHITELISTED/DISABLED = aman.
 */
object DataSaverHelper {

    fun isRestricted(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        return cm.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
    }

    /** Buka layar "Data tanpa batasan" untuk aplikasi ini. Fallback: detail aplikasi. */
    fun openUnrestrictedDataSettings(context: Context): Boolean {
        val direct = Intent(
            Settings.ACTION_IGNORE_BACKGROUND_DATA_RESTRICTIONS_SETTINGS,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(direct)
            true
        } catch (_: ActivityNotFoundException) {
            OemAutostartHelper.openAppDetails(context)
        }
    }
}
