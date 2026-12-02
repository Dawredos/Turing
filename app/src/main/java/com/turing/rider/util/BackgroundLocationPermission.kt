package com.turing.rider.util

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.turing.rider.R

/**
 * Izin lokasi latar belakang (ACCESS_BACKGROUND_LOCATION), langkah KE-2 setelah ACCESS_FINE_LOCATION.
 *
 *  - Android 10 (API 29): bisa diminta lewat dialog runtime biasa.
 *  - Android 11+ (API 30+): wajib terpisah dari izin akurat; sistem membawa pengguna ke halaman pengaturan.
 *  - Android 8-9 (API 26-28): izin ini tidak ada; lokasi di latar cukup dengan foreground service.
 *
 * Aplikasi tetap berfungsi bila izin ini ditolak (layar dijaga menyala saat melacak).
 * Catatan Google Play: aplikasi yang meminta izin ini wajib mengisi Formulir Deklarasi Izin Lokasi di Play Console.
 */
object BackgroundLocationPermission {

    private const val PREFS = "myturing_permission"
    private const val KEY_PROMPTED = "bg_location_prompted"

    /** Izin ini hanya ada di Android 10+. */
    fun isApplicable(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    fun hasFine(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    /** true jika izin latar belakang sudah diberikan, atau tidak diperlukan di versi Android ini. */
    fun isGranted(context: Context): Boolean =
        !isApplicable() || ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_BACKGROUND_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

    /** Tanyakan otomatis hanya sekali, dan hanya bila izin akurat sudah ada (urutan dua langkah). */
    fun shouldPrompt(context: Context): Boolean =
        isApplicable() && hasFine(context) && !isGranted(context) &&
            !context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_PROMPTED, false)

    fun markPrompted(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_PROMPTED, true).apply()
    }

    /** Dialog penjelasan (Indonesia). [onContinue] meluncurkan permintaan izin dari Fragment pemanggil. */
    fun showRationale(context: Context, onContinue: () -> Unit) {
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.bg_loc_title)
            .setMessage(R.string.bg_loc_message)
            .setPositiveButton(R.string.bg_loc_continue) { _, _ -> onContinue() }
            .setNegativeButton(R.string.bg_loc_later, null)
            .show()
    }
}
