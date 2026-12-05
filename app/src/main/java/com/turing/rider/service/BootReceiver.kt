package com.turing.rider.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Nyalakan layanan siaga lagi setelah HP restart atau aplikasi diperbarui (bila diaktifkan di Pengaturan). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val a = intent?.action
        if (a == Intent.ACTION_BOOT_COMPLETED || a == Intent.ACTION_MY_PACKAGE_REPLACED) {
            AlertService.startIfEnabled(context)
        }
    }
}
