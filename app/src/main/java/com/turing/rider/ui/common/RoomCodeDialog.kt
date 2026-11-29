package com.turing.rider.ui.common

import android.content.Context
import android.text.InputType
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.turing.rider.R
import com.turing.rider.radar.RiderProfile

/**
 * Dialog kode rombongan, dipakai Radar (peta) dan Interkom Internet agar keduanya selalu
 * memakai kode yang sama. Perubahan langsung tersimpan di [RiderProfile].
 */
object RoomCodeDialog {

    fun show(context: Context) {
        RiderProfile.init(context)
        val edit = EditText(context).apply {
            setText(RiderProfile.room.value)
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
                }
            }
            .setNeutralButton(R.string.radar_room_random) { _, _ ->
                RiderProfile.setRoom(RiderProfile.randomRoom())
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }
}
