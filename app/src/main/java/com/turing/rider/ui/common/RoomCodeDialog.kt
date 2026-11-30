package com.turing.rider.ui.common

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.text.InputType
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.turing.rider.R
import com.turing.rider.radar.RiderProfile

/**
 * Dialog kode ruang, dipakai Radar (peta) dan Interkom Internet agar keduanya selalu memakai kode yang sama.
 *
 * Alur Room Code:
 *  - Rider A menekan "Buat Kode" -> kode pendek (mis. `TUR-K7M2Q`) dibuat, disimpan, dan disalin ke clipboard
 *    untuk dibagikan.
 *  - Rider B mengetik kode itu lalu menekan "Gabung".
 * Keduanya lalu bertemu lewat signaling (Firebase) pada ruang yang sama; audio tetap langsung P2P.
 *
 * [onRoomChanged] dipanggil setelah kode benar-benar berganti (mis. untuk menyambung ulang Interkom yang sedang aktif).
 */
object RoomCodeDialog {

    fun show(context: Context, onRoomChanged: (() -> Unit)? = null) {
        RiderProfile.init(context)
        val before = RiderProfile.room.value
        val edit = EditText(context).apply {
            setText(RiderProfile.formatRoom(before))
            setSelection(text.length)
            hint = context.getString(R.string.radar_room_hint)
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        val pad = (20 * context.resources.displayMetrics.density).toInt()
        val holder = FrameLayout(context).apply {
            setPadding(pad, pad / 2, pad, 0)
            addView(edit)
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.radar_room_title)
            .setMessage(R.string.radar_room_message)
            .setView(holder)
            .setPositiveButton(R.string.radar_room_save) { _, _ ->
                if (!RiderProfile.setRoom(edit.text.toString())) {
                    Toast.makeText(context, R.string.radar_room_invalid, Toast.LENGTH_LONG).show()
                } else {
                    val now = RiderProfile.room.value
                    Toast.makeText(
                        context, context.getString(R.string.room_joined, RiderProfile.formatRoom(now)), Toast.LENGTH_SHORT
                    ).show()
                    if (now != before) onRoomChanged?.invoke()
                }
            }
            .setNeutralButton(R.string.radar_room_random) { _, _ ->
                val code = RiderProfile.shortRoomCode()
                RiderProfile.setRoom(code)
                val shown = RiderProfile.formatRoom(RiderProfile.room.value)
                copyToClipboard(context, shown)
                Toast.makeText(context, context.getString(R.string.room_created, shown), Toast.LENGTH_LONG).show()
                onRoomChanged?.invoke()
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun copyToClipboard(context: Context, text: String) {
        try {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Kode ruang", text))
        } catch (_: Exception) { /* clipboard tidak tersedia: kode tetap tampil di tombol */ }
    }
}
