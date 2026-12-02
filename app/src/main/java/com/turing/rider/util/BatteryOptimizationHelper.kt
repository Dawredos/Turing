package com.turing.rider.util

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings

/**
 * Pengecualian optimasi baterai (Doze). TIDAK pernah dipanggil otomatis: hanya saat pengguna menekan tombol
 * "Kecualikan dari optimasi baterai" di Profil.
 *
 * RISIKO KEBIJAKAN GOOGLE PLAY: izin REQUEST_IGNORE_BATTERY_OPTIMIZATIONS dan intent
 * ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS hanya boleh dipakai aplikasi yang INTI fungsinya rusak tanpa
 * pengecualian ini. Tanpa pembenaran yang sah, Google Play dapat menolak/menangguhkan aplikasi. Untuk rilis Play,
 * pertimbangkan membuang izin di manifest dan hanya memakai [openSettingsList] (tidak butuh izin, pengguna memilih sendiri).
 * Foreground service lokasi + izin lokasi latar biasanya sudah cukup; tombol ini bantuan untuk perangkat agresif
 * (Xiaomi/Oppo/Vivo/Samsung) yang tetap membekukan aplikasi.
 */
object BatteryOptimizationHelper {

    fun isIgnoring(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    /**
     * Buka dialog sistem "izinkan aplikasi berjalan di latar belakang". Jika sudah dikecualikan atau intent tidak
     * tersedia di perangkat, buka daftar pengaturan optimasi baterai.
     * @return false jika tidak ada halaman pengaturan yang bisa dibuka.
     */
    @SuppressLint("BatteryLife") // sengaja: lihat risiko kebijakan Play di KDoc kelas ini
    fun requestIgnore(context: Context): Boolean {
        if (!isIgnoring(context)) {
            val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                .setData(Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(direct)
                return true
            } catch (_: ActivityNotFoundException) {
                // lanjut ke daftar pengaturan
            } catch (_: SecurityException) {
            }
        }
        return openSettingsList(context)
    }

    fun openSettingsList(context: Context): Boolean {
        val list = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(list)
            true
        } catch (_: ActivityNotFoundException) {
            false
        }
    }
}
