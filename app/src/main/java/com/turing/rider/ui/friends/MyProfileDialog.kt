package com.turing.rider.ui.friends

import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.turing.rider.R
import com.turing.rider.databinding.DialogMyProfileBinding
import com.turing.rider.radar.RiderProfile
import com.turing.rider.social.Avatar
import com.turing.rider.social.HandleResult
import com.turing.rider.social.SocialDirectory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Editor "Profil saya": foto, nama, ID teman (unik bawaan / kustom), bio. Tersimpan lalu dipublikasikan ke rider lain. */
class MyProfileDialog : DialogFragment() {
    private var _b: DialogMyProfileBinding? = null
    private var avatar = ""

    private val picker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@registerForActivityResult
        val ctx = context?.applicationContext ?: return@registerForActivityResult
        lifecycleScope.launch {
            val enc = withContext(Dispatchers.IO) { Avatar.encode(ctx, uri) }
            val b = _b ?: return@launch
            if (enc == null) {
                Toast.makeText(ctx, R.string.social_avatar_failed, Toast.LENGTH_SHORT).show()
            } else {
                avatar = enc
                Avatar.bind(b.ivAvatar, avatar, RiderProfile.name.value, RiderProfile.color.value)
            }
        }
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val ctx = requireContext()
        SocialDirectory.init(ctx)
        val b = DialogMyProfileBinding.inflate(layoutInflater)
        _b = b
        avatar = savedInstanceState?.getString("avatar") ?: SocialDirectory.avatar.value
        b.etName.setText(RiderProfile.name.value)
        b.etHandle.setText(SocialDirectory.handle.value)
        b.etBio.setText(SocialDirectory.bio.value)
        Avatar.bind(b.ivAvatar, avatar, RiderProfile.name.value, RiderProfile.color.value)
        val pick = { picker.launch("image/*") }
        b.ivAvatar.setOnClickListener { pick() }
        b.tvAvatarHint.setOnClickListener { pick() }
        b.btnDefaultHandle.setOnClickListener { b.etHandle.setText(SocialDirectory.defaultHandle()) }
        b.btnCopyId.setOnClickListener {
            val id = "@" + SocialDirectory.handle.value
            ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("ID", id))
            Toast.makeText(ctx, getString(R.string.social_id_copied, id), Toast.LENGTH_SHORT).show()
        }
        b.btnShareId.setOnClickListener {
            val text = getString(R.string.social_share_text, "@" + SocialDirectory.handle.value)
            startActivity(
                Intent.createChooser(
                    Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null
                )
            )
        }
        val dialog = MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.social_my_profile)
            .setView(b.root)
            .setPositiveButton(R.string.social_save, null)
            .setNegativeButton(R.string.common_cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { save(dialog) }
        }
        return dialog
    }

    private fun save(dialog: AlertDialog) {
        val b = _b ?: return
        val ctx = requireContext().applicationContext
        val name = b.etName.text?.toString().orEmpty()
        if (RiderProfile.sanitizeName(name) == null) {
            showError(getString(R.string.radar_profile_invalid)); return
        }
        val handle = SocialDirectory.normalizeHandle(b.etHandle.text?.toString().orEmpty())
        if (!SocialDirectory.isValidHandle(handle)) {
            showError(getString(R.string.social_handle_invalid)); return
        }
        val positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        positive.isEnabled = false
        b.tvError.isVisible = false
        val bio = b.etBio.text?.toString().orEmpty()
        val picked = avatar
        val app = ctx
        viewLifecycleOwnerOrScope().launch {
            val res = SocialDirectory.changeHandle(handle)
            when (res) {
                HandleResult.OK -> {
                    RiderProfile.setProfile(name, RiderProfile.color.value)
                    SocialDirectory.saveBioAvatar(bio, picked)
                    SocialDirectory.publishMyProfile()
                    com.turing.rider.account.AccountManager.markDirty()
                    Toast.makeText(app, R.string.profile_saved, Toast.LENGTH_SHORT).show()
                    dismissAllowingStateLoss()
                }
                HandleResult.TAKEN -> { positive.isEnabled = true; showError(getString(R.string.social_handle_taken, handle)) }
                HandleResult.INVALID -> { positive.isEnabled = true; showError(getString(R.string.social_handle_invalid)) }
                HandleResult.AUTH_FAILED -> { positive.isEnabled = true; showError(getString(R.string.social_auth_failed)) }
                HandleResult.OFFLINE -> { positive.isEnabled = true; showError(getString(R.string.social_offline)) }
            }
        }
    }

    private fun viewLifecycleOwnerOrScope() = lifecycleScope

    private fun showError(msg: String) {
        val b = _b ?: return
        b.tvError.text = msg
        b.tvError.isVisible = true
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("avatar", avatar)
    }

    override fun onDestroyView() {
        _b = null
        super.onDestroyView()
    }

    companion object {
        fun show(fm: FragmentManager) {
            if (fm.findFragmentByTag("my_profile") != null) return
            MyProfileDialog().show(fm, "my_profile")
        }
    }
}
