package com.turing.rider.ui.account

import android.os.Bundle
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.turing.rider.R
import com.turing.rider.account.AccountManager
import com.turing.rider.account.AccountState
import com.turing.rider.account.BackupMeta
import com.turing.rider.account.SignInResult
import com.turing.rider.databinding.SheetAccountBinding
import kotlinx.coroutines.launch

/** Masuk (Google / Email) atau lanjut sebagai tamu; setelah masuk: cadangan progress, pulihkan, keluar. */
class AccountSheet : BottomSheetDialogFragment() {
    private var _b: SheetAccountBinding? = null
    private val b get() = _b!!

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View =
        SheetAccountBinding.inflate(i, c, false).also { _b = it }.root

    override fun onDestroyView() { _b = null; super.onDestroyView() }

    override fun onViewCreated(v: View, s: Bundle?) {
        AccountManager.markGateSeen()
        b.btnGoogle.setOnClickListener { signIn { AccountManager.signInWithGoogle(requireActivity()) } }
        b.btnEmailToggle.setOnClickListener { b.groupEmail.isVisible = !b.groupEmail.isVisible }
        b.btnEmailGo.setOnClickListener {
            val email = b.etEmail.text?.toString().orEmpty().trim()
            val pass = b.etPassword.text?.toString().orEmpty()
            if (email.isEmpty() || pass.isEmpty()) { error(getString(R.string.acc_err_fill)); return@setOnClickListener }
            signIn { AccountManager.signInWithEmail(email, pass) }
        }
        b.btnGuest.setOnClickListener { dismiss() }
        b.swAuto.isChecked = AccountManager.autoBackup()
        b.swAuto.setOnCheckedChangeListener { _, on -> AccountManager.setAutoBackup(on) }
        b.btnBackup.setOnClickListener { backupNow() }
        b.btnRestore.setOnClickListener { askRestore(manual = true) }
        b.btnSignOut.setOnClickListener { confirmSignOut() }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                AccountManager.state.collect { render(it) }
            }
        }
    }

    private fun render(st: AccountState) {
        b.groupGuest.isVisible = !st.signedIn
        b.groupUser.isVisible = st.signedIn
        if (st.signedIn) {
            b.tvTitle.text = getString(R.string.acc_title_in)
            b.tvSubtitle.text = getString(R.string.acc_signed_as, st.label.ifBlank { st.provider }, st.provider)
            b.tvLastBackup.text =
                if (st.lastBackup > 0) getString(R.string.acc_last_backup, DateUtils.getRelativeTimeSpanString(st.lastBackup))
                else getString(R.string.acc_never_backup)
        } else {
            b.tvTitle.text = getString(R.string.acc_title_guest)
            b.tvSubtitle.text = getString(R.string.acc_subtitle_guest)
        }
    }

    private fun busy(on: Boolean) {
        _b?.progress?.isVisible = on
        _b?.let {
            it.btnGoogle.isEnabled = !on; it.btnEmailGo.isEnabled = !on; it.btnBackup.isEnabled = !on
            it.btnRestore.isEnabled = !on; it.btnSignOut.isEnabled = !on; it.btnEmailToggle.isEnabled = !on
        }
        if (on) _b?.tvError?.isVisible = false
    }

    private fun detail(): String = AccountManager.lastError.let { if (it.isBlank()) "" else "\n[$it]" }

    private fun error(msg: String) {
        _b?.tvError?.text = msg
        _b?.tvError?.isVisible = true
    }

    private fun signIn(block: suspend () -> SignInResult) {
        busy(true)
        viewLifecycleOwner.lifecycleScope.launch {
            val r = block()
            busy(false)
            when (r) {
                SignInResult.LINKED -> {
                    Toast.makeText(requireContext().applicationContext, R.string.acc_welcome, Toast.LENGTH_SHORT).show()
                    AccountManager.backup() // simpan progress yang sudah ada di HP ini
                    AccountManager.refresh()
                }
                SignInResult.SWITCHED -> onSwitched()
                SignInResult.CANCELLED -> Unit
                SignInResult.NOT_CONFIGURED -> error(getString(R.string.acc_err_not_configured))
                SignInResult.NO_NETWORK -> error(getString(R.string.acc_err_network) + detail())
                SignInResult.NO_GOOGLE_ACCOUNT -> error(getString(R.string.acc_err_no_google) + detail())
                SignInResult.PROVIDER_DISABLED -> error(getString(R.string.acc_err_provider))
                SignInResult.WRONG_PASSWORD -> error(getString(R.string.acc_err_wrong_password))
                SignInResult.WEAK_PASSWORD -> error(getString(R.string.acc_err_weak))
                SignInResult.INVALID_EMAIL -> error(getString(R.string.acc_err_email))
                SignInResult.FAILED -> error(getString(R.string.acc_err_failed) + detail())
            }
        }
    }

    /** Masuk ke akun yang sudah ada (mis. HP baru): tawarkan memulihkan cadangannya. */
    private fun onSwitched() {
        busy(true)
        viewLifecycleOwner.lifecycleScope.launch {
            val meta = AccountManager.peek()
            busy(false)
            if (meta == null) {
                // Akun ada tetapi belum pernah mencadangkan: identitas HP ini diganti agar profil publik bisa ditulis akun ini
                AccountManager.adoptNewIdentity()
                AccountManager.backup()
                AccountManager.restartApp(requireContext())
            } else {
                showRestoreDialog(meta, mandatory = true)
            }
        }
    }

    private fun askRestore(manual: Boolean) {
        busy(true)
        viewLifecycleOwner.lifecycleScope.launch {
            val meta = AccountManager.peek()
            busy(false)
            if (meta == null) error(getString(R.string.acc_no_backup)) else showRestoreDialog(meta, mandatory = !manual)
        }
    }

    private fun showRestoreDialog(meta: BackupMeta, mandatory: Boolean) {
        val whenTxt = DateUtils.getRelativeTimeSpanString(meta.ts)
        val d = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.acc_restore_title)
            .setMessage(getString(R.string.acc_restore_msg, meta.trips, meta.friends, meta.bikes, whenTxt))
            .setCancelable(!mandatory)
            .setPositiveButton(R.string.acc_restore_yes) { _, _ -> doRestore() }
        if (mandatory) {
            d.setNegativeButton(R.string.acc_restore_skip) { _, _ ->
                // Mulai baru dengan akun ini: cadangan lama akan tertimpa pada pencadangan berikutnya
                AccountManager.adoptNewIdentity()
                AccountManager.restartApp(requireContext())
            }
        } else d.setNegativeButton(R.string.common_cancel, null)
        d.show()
    }

    private fun doRestore() {
        busy(true)
        viewLifecycleOwner.lifecycleScope.launch {
            val ok = AccountManager.restore()
            busy(false)
            if (ok) {
                Toast.makeText(requireContext().applicationContext, R.string.acc_restored, Toast.LENGTH_LONG).show()
                AccountManager.restartApp(requireContext())
            } else error(getString(R.string.acc_err_restore))
        }
    }

    private fun backupNow() {
        busy(true)
        viewLifecycleOwner.lifecycleScope.launch {
            val ok = AccountManager.backup()
            busy(false)
            if (ok) Toast.makeText(requireContext().applicationContext, R.string.acc_backup_done, Toast.LENGTH_SHORT).show()
            else error(getString(R.string.acc_err_backup))
        }
    }

    private fun confirmSignOut() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.acc_signout_title)
            .setMessage(R.string.acc_signout_msg)
            .setPositiveButton(R.string.acc_sign_out) { _, _ ->
                busy(true)
                viewLifecycleOwner.lifecycleScope.launch {
                    val ok = AccountManager.signOutAndWipe()
                    busy(false)
                    if (ok) AccountManager.restartApp(requireContext()) else error(getString(R.string.acc_err_signout))
                }
            }
            .setNegativeButton(R.string.common_cancel, null)
            .show()
    }

    companion object {
        fun show(fm: FragmentManager) {
            if (fm.isStateSaved || fm.findFragmentByTag("account") != null) return
            AccountSheet().show(fm, "account")
        }
    }
}
