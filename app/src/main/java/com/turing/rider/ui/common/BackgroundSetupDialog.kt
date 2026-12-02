package com.turing.rider.ui.common

import android.Manifest
import android.app.Dialog
import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.turing.rider.R
import com.turing.rider.util.BackgroundLocationPermission
import com.turing.rider.util.BatteryOptimizationHelper
import com.turing.rider.util.DataSaverHelper
import com.turing.rider.util.OemAutostartHelper

/**
 * Daftar periksa pengaturan latar belakang dalam SATU dialog (bukan rentetan dialog sistem).
 * Pengguna menekan "Atur" per baris, satu per satu; status dimuat ulang saat kembali dari halaman pengaturan.
 *
 * [showIfNeeded] dipanggil sebelum/saat memulai GPS atau Interkom. Tidak memblokir apa pun, dan tidak muncul bila:
 * semua sudah beres, pengguna memilih "Jangan tampilkan lagi", atau sudah tampil dalam [MIN_INTERVAL_MS] terakhir.
 */
class BackgroundSetupDialog : DialogFragment() {

    private class Row(
        val titleRes: Int,
        val descRes: Int,
        val actionRes: Int,
        val pending: (Context) -> Boolean,
        val act: (BackgroundSetupDialog) -> Unit
    )

    private val bgLocationLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { refresh() }

    private var content: LinearLayout? = null
    private val bindings = ArrayList<Pair<Row, View>>()

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val ctx = requireContext()
        val root = LayoutInflater.from(ctx).inflate(R.layout.dialog_background_setup, null)
        content = root.findViewById(R.id.setupRows)
        bindings.clear()
        rows(ctx).forEach { row ->
            val v = LayoutInflater.from(ctx).inflate(R.layout.item_setup_row, content, false)
            v.findViewById<TextView>(R.id.tvSetupTitle).setText(row.titleRes)
            v.findViewById<TextView>(R.id.tvSetupDesc).setText(row.descRes)
            v.findViewById<Button>(R.id.btnSetupAction).apply {
                setText(row.actionRes)
                setOnClickListener { row.act(this@BackgroundSetupDialog) }
            }
            content?.addView(v)
            bindings += row to v
        }
        refresh()
        return MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.setup_title)
            .setView(root)
            .setPositiveButton(R.string.setup_done, null)
            .setNeutralButton(R.string.setup_never) { _, _ -> prefs(ctx).edit().putBoolean(KEY_NEVER, true).apply() }
            .create()
    }

    override fun onResume() {
        super.onResume()
        refresh() // kembali dari halaman pengaturan sistem
    }

    private fun refresh() {
        val ctx = context ?: return
        var anyPending = false
        bindings.forEach { (row, v) ->
            val pending = row.pending(ctx)
            anyPending = anyPending || pending
            v.findViewById<TextView>(R.id.tvSetupTitle).text =
                getString(if (pending) R.string.setup_item_pending else R.string.setup_item_ok, getString(row.titleRes))
            v.findViewById<Button>(R.id.btnSetupAction).isVisible = pending
        }
        (dialog as? AlertDialog)?.getButton(AlertDialog.BUTTON_POSITIVE)
            ?.setText(if (anyPending) R.string.setup_later else R.string.setup_done)
    }

    private fun rows(ctx: Context): List<Row> {
        val list = ArrayList<Row>()
        if (BackgroundLocationPermission.isApplicable() && BackgroundLocationPermission.hasFine(ctx)) {
            list += Row(R.string.setup_bgloc_title, R.string.setup_bgloc_desc, R.string.setup_action,
                { !BackgroundLocationPermission.isGranted(it) }) {
                it.bgLocationLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            }
        }
        list += Row(R.string.setup_battery_title, R.string.setup_battery_desc, R.string.setup_action,
            { !BatteryOptimizationHelper.isIgnoring(it) }) {
            BatteryOptimizationHelper.requestIgnore(it.requireContext())
        }
        list += Row(R.string.setup_data_title, R.string.setup_data_desc, R.string.setup_action,
            { DataSaverHelper.isRestricted(it) }) {
            DataSaverHelper.openUnrestrictedDataSettings(it.requireContext())
        }
        if (OemAutostartHelper.isStrictOem()) {
            list += Row(R.string.setup_autostart_title, R.string.setup_autostart_desc, R.string.setup_action,
                { !OemAutostartHelper.isMarkedDone(it) }) {
                OemAutostartHelper.openAutostartSettings(it.requireContext())
            }
        }
        return list
    }

    companion object {
        private const val TAG = "BackgroundSetupDialog"
        private const val PREFS = "myturing_setup"
        private const val KEY_NEVER = "never"
        private const val KEY_LAST = "last_shown"
        private const val MIN_INTERVAL_MS = 24 * 60 * 60 * 1000L

        private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        private fun anyPending(c: Context): Boolean =
            (BackgroundLocationPermission.isApplicable() && BackgroundLocationPermission.hasFine(c) &&
                !BackgroundLocationPermission.isGranted(c)) ||
                !BatteryOptimizationHelper.isIgnoring(c) ||
                DataSaverHelper.isRestricted(c) ||
                (OemAutostartHelper.isStrictOem() && !OemAutostartHelper.isMarkedDone(c))

        /** Tampil otomatis maksimal sehari sekali dan hanya jika ada yang belum beres. */
        fun showIfNeeded(context: Context, fm: FragmentManager) {
            val p = prefs(context)
            if (p.getBoolean(KEY_NEVER, false)) return
            if (System.currentTimeMillis() - p.getLong(KEY_LAST, 0L) < MIN_INTERVAL_MS) return
            if (!anyPending(context)) return
            p.edit().putLong(KEY_LAST, System.currentTimeMillis()).apply()
            show(fm)
        }

        /** Dari tombol manual di Profil: selalu tampil. */
        fun show(fm: FragmentManager) {
            if (fm.isStateSaved || fm.findFragmentByTag(TAG) != null) return
            BackgroundSetupDialog().show(fm, TAG)
        }
    }
}
