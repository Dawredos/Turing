package com.turing.rider.ui.friends

import android.app.Dialog
import android.os.Bundle
import android.widget.Toast
import androidx.core.os.bundleOf
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.turing.rider.R
import com.turing.rider.databinding.DialogFriendProfileBinding
import com.turing.rider.radar.RadarPalette
import com.turing.rider.social.Avatar
import com.turing.rider.social.SocialDirectory
import kotlinx.coroutines.launch

/** Profil publik seorang teman (dimuat dari Firebase) dengan aksi Chat dan "Undang ke Interkom". */
class FriendProfileDialog : DialogFragment() {
    private var _b: DialogFriendProfileBinding? = null

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val ctx = requireContext()
        val id = requireArguments().getString(ARG_ID).orEmpty()
        val name = requireArguments().getString(ARG_NAME).orEmpty()
        val color = requireArguments().getInt(ARG_COLOR).takeIf { it != 0 } ?: RadarPalette.forId(id)
        val b = DialogFriendProfileBinding.inflate(layoutInflater)
        _b = b
        Avatar.bind(b.ivAvatar, "", name, color)
        b.tvName.text = name
        b.tvHandle.text = ""
        b.tvBio.text = ""
        b.tvInfo.setText(R.string.social_loading)

        lifecycleScope.launch {
            val p = SocialDirectory.fetchProfile(id)
            val bb = _b ?: return@launch
            if (p == null) {
                bb.tvInfo.setText(R.string.social_profile_unavailable)
            } else {
                bb.tvInfo.text = ""
                Avatar.bind(bb.ivAvatar, p.avatar, p.name, p.color)
                bb.tvName.text = p.name
                bb.tvHandle.text = if (p.handle.isBlank()) "" else "@" + p.handle
                bb.tvBio.text = p.bio
            }
        }

        return MaterialAlertDialogBuilder(ctx)
            .setView(b.root)
            .setPositiveButton(R.string.social_chat) { _, _ -> ChatSheet.show(parentFragmentManager, id, name) }
            .setNeutralButton(R.string.social_invite) { _, _ ->
                SocialDirectory.sendInvite(id) { r ->
                    val app = ctx.applicationContext
                    val msg = when (r) {
                        com.turing.rider.social.InviteResult.SENT -> app.getString(
                            R.string.social_invite_sent, name,
                            com.turing.rider.radar.RiderProfile.formatRoom(com.turing.rider.radar.RiderProfile.room.value)
                        )
                        com.turing.rider.social.InviteResult.NEED_INTERNET_MODE -> app.getString(R.string.invite_need_internet)
                        com.turing.rider.social.InviteResult.FAILED -> app.getString(R.string.invite_failed)
                    }
                    Toast.makeText(app, msg, Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton(R.string.common_close, null)
            .create()
    }

    override fun onDestroyView() {
        _b = null
        super.onDestroyView()
    }

    companion object {
        private const val ARG_ID = "id"
        private const val ARG_NAME = "name"
        private const val ARG_COLOR = "color"
        fun show(fm: FragmentManager, riderId: String, name: String, color: Int) {
            FriendProfileDialog().apply {
                arguments = bundleOf(ARG_ID to riderId, ARG_NAME to name, ARG_COLOR to color)
            }.show(fm, "friend_profile")
        }
    }
}
