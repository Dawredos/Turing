package com.turing.rider.ui.friends

import android.app.Dialog
import android.os.Bundle
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.turing.rider.R
import com.turing.rider.databinding.DialogAddFriendBinding
import com.turing.rider.radar.RiderProfile
import com.turing.rider.social.Avatar
import com.turing.rider.social.PublicProfile
import com.turing.rider.social.SocialDirectory
import kotlinx.coroutines.launch

/** Tambah teman lewat ID: ketik ID -> Cari -> pratinjau profil -> Tambah. */
class AddFriendDialog : DialogFragment() {
    private var _b: DialogAddFriendBinding? = null
    private var found: PublicProfile? = null

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val ctx = requireContext()
        SocialDirectory.init(ctx)
        val b = DialogAddFriendBinding.inflate(layoutInflater)
        _b = b
        b.tvMyId.text = getString(R.string.social_my_id_line, SocialDirectory.handle.value)
        val dialog = MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.social_add_friend)
            .setView(b.root)
            .setPositiveButton(R.string.social_search, null)
            .setNegativeButton(R.string.common_cancel, null)
            .create()
        dialog.setOnShowListener {
            val positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            positive.setOnClickListener { if (found == null) search(positive) else add() }
            b.etFriendId.setOnEditorActionListener { _, id, _ ->
                if (id == EditorInfo.IME_ACTION_SEARCH) { positive.performClick(); true } else false
            }
            b.etFriendId.addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(s: android.text.Editable?) {
                    if (found != null) { // ID diubah lagi: kembali ke mode cari
                        found = null
                        b.cardPreview.isVisible = false
                        positive.setText(R.string.social_search)
                    }
                }
                override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) = Unit
                override fun onTextChanged(s: CharSequence?, st: Int, b4: Int, c: Int) = Unit
            })
        }
        return dialog
    }

    private fun search(positive: android.widget.Button) {
        val b = _b ?: return
        val h = SocialDirectory.normalizeHandle(b.etFriendId.text?.toString().orEmpty())
        if (!SocialDirectory.isValidHandle(h)) { msg(getString(R.string.social_handle_invalid), true); return }
        if (h == SocialDirectory.handle.value) { msg(getString(R.string.social_add_self), true); return }
        positive.isEnabled = false
        b.progress.isVisible = true
        msg("", false)
        lifecycleScope.launch {
            val result = try { SocialDirectory.lookup(h) to true } catch (e: Exception) { null to false }
            val bb = _b ?: return@launch
            bb.progress.isVisible = false
            positive.isEnabled = true
            val (p, reachable) = result
            when {
                !reachable -> msg(getString(R.string.social_offline), true)
                p == null -> msg(getString(R.string.social_not_found, h), true)
                p.riderId == RiderProfile.riderId -> msg(getString(R.string.social_add_self), true)
                else -> {
                    found = p
                    bb.cardPreview.isVisible = true
                    Avatar.bind(bb.ivPAvatar, p.avatar, p.name, p.color)
                    bb.tvPName.text = p.name
                    bb.tvPHandle.text = "@" + p.handle.ifBlank { h }
                    bb.tvPBio.text = p.bio
                    bb.tvPBio.isVisible = p.bio.isNotBlank()
                    positive.setText(R.string.social_add)
                }
            }
        }
    }

    private fun add() {
        val p = found ?: return
        SocialDirectory.addFriend(p)
        Toast.makeText(requireContext(), getString(R.string.social_friend_added, p.name), Toast.LENGTH_SHORT).show()
        dismissAllowingStateLoss()
    }

    private fun msg(text: String, error: Boolean) {
        val b = _b ?: return
        b.tvMsg.text = text
        b.tvMsg.isVisible = text.isNotEmpty()
        b.tvMsg.setTextColor(requireContext().getColor(if (error) R.color.turing_error else R.color.turing_text_secondary))
    }

    override fun onDestroyView() {
        _b = null
        super.onDestroyView()
    }

    companion object {
        fun show(fm: FragmentManager) {
            if (fm.findFragmentByTag("add_friend") != null) return
            AddFriendDialog().show(fm, "add_friend")
        }
    }
}
