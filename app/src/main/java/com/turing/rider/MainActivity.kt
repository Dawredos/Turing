package com.turing.rider

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.SystemBarStyle
import androidx.activity.addCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.commit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.turing.rider.databinding.ActivityMainBinding
import com.turing.rider.location.LocationHub
import com.turing.rider.social.AppVisibility
import com.turing.rider.social.ChatNotifier
import com.turing.rider.social.ChatRepository
import com.turing.rider.social.IncomingChat
import com.turing.rider.ui.friends.ChatSheet
import com.turing.rider.ui.friends.TemanFragment
import com.turing.rider.ui.garage.GarageFragment
import com.turing.rider.ui.intercom.IntercomFragment
import com.turing.rider.ui.map.MapFragment
import com.turing.rider.ui.profile.ProfileFragment
import com.turing.rider.util.AppShutdown
import com.turing.rider.util.PermissionHelper
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    /** Tag fragment yang sedang tampil; disimpan agar pulih setelah proses/Activity dibuat ulang. */
    private var currentTag = TAG_MAP

    /** Chat yang harus dibuka setelah Activity kembali RESUMED (dari ketukan notifikasi). */
    private var pendingChat: Pair<String, String>? = null

    private var exitDialog: androidx.appcompat.app.AlertDialog? = null

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            if (result.values.any { !it }) showPermissionDeniedSnackbar()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }

        currentTag = savedInstanceState?.getString(KEY_TAG) ?: TAG_MAP

        if (savedInstanceState == null) {
            addAllFragments()
        } else {
            // Fragment sudah dipulihkan FragmentManager; cukup terapkan ulang mana yang tampil.
            addMissingFragments()
            showFragment(currentTag)
            binding.bottomNav.selectedItemId = navIdFor(currentTag)
        }

        setupBottomNav()
        setupBackNavigation()
        requestPermissionsIfNeeded()
        observeChatBanner()
        observeInvites()
        observeGroupAlerts()
        if (savedInstanceState == null) handleChatIntent(intent)
        // Pertama kali dibuka: tawarkan masuk (Google/Email) atau lanjut sebagai tamu
        if (savedInstanceState == null && !com.turing.rider.account.AccountManager.gateSeen()) {
            binding.root.postDelayed({
                if (!isFinishing && !isDestroyed) com.turing.rider.ui.account.AccountSheet.show(supportFragmentManager)
            }, 700)
        }
    }

    override fun onStart() {
        super.onStart()
        AppVisibility.started()
        ChatRepository.startSync()
        com.turing.rider.social.SocialDirectory.startListening()
        com.turing.rider.social.GroupAlerts.startListening(this)
        com.turing.rider.service.AlertService.startIfEnabled(this)
    }

    override fun onDestroy() {
        exitDialog?.dismiss()
        exitDialog = null
        inviteDialog?.dismiss()
        inviteDialog = null
        super.onDestroy()
    }

    override fun onStop() {
        com.turing.rider.account.AccountManager.backupIfDue()
        AppVisibility.stopped()
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        pendingChat?.let { (id, name) ->
            pendingChat = null
            openChat(id, name)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleChatIntent(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_TAG, currentTag)
    }

    /**
     * PERBAIKAN BUG TUMPANG-TINDIH: ketiga fragment ditambahkan DAN disembunyikan dalam SATU transaksi.
     * Versi lama memanggil showFragment() tepat setelah commit{} yang asinkron, sehingga
     * findFragmentByTag() masih null dan tidak ada fragment yang di-hide: Peta, Garasi, dan Interkom
     * tampil menumpuk. Sekarang hanya MapFragment yang terlihat saat aplikasi dibuka.
     */
    private fun addAllFragments() {
        val map = MapFragment()
        val others = listOf(
            TAG_GARAGE to GarageFragment(),
            TAG_INTERCOM to IntercomFragment(),
            TAG_FRIENDS to TemanFragment(),
            TAG_PROFILE to ProfileFragment()
        )
        supportFragmentManager.commit {
            setReorderingAllowed(true)
            add(R.id.fragmentContainer, map, TAG_MAP)
            setMaxLifecycle(map, Lifecycle.State.RESUMED)
            others.forEach { (tag, f) ->
                add(R.id.fragmentContainer, f, tag)
                hide(f)
                setMaxLifecycle(f, Lifecycle.State.STARTED)
            }
        }
    }

    /** Pemulihan state dari versi lama: tambahkan tab baru yang belum ada. */
    private fun addMissingFragments() {
        val fm = supportFragmentManager
        fm.commit {
            setReorderingAllowed(true)
            listOf<Pair<String, () -> Fragment>>(
                TAG_FRIENDS to { TemanFragment() },
                TAG_PROFILE to { ProfileFragment() }
            ).forEach { (tag, make) ->
                if (fm.findFragmentByTag(tag) == null) {
                    val f = make()
                    add(R.id.fragmentContainer, f, tag)
                    hide(f)
                    setMaxLifecycle(f, Lifecycle.State.STARTED)
                }
            }
        }
    }

    private fun setupBottomNav() {
        binding.bottomNav.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_map -> showFragment(TAG_MAP)
                R.id.nav_garage -> showFragment(TAG_GARAGE)
                R.id.nav_intercom -> showFragment(TAG_INTERCOM)
                R.id.nav_friends -> showFragment(TAG_FRIENDS)
                R.id.nav_profile -> showFragment(TAG_PROFILE)
                else -> return@setOnItemSelectedListener false
            }
            true
        }
        binding.bottomNav.setOnItemReselectedListener { /* abaikan */ }
    }

    /** show/hide agar state peta & interkom tidak hilang saat pindah tab. Hanya satu layar terlihat. */
    private fun showFragment(tag: String) {
        currentTag = tag
        val fm = supportFragmentManager
        fm.commit {
            setReorderingAllowed(true)
            ALL_TAGS.forEach { t ->
                val f: Fragment = fm.findFragmentByTag(t) ?: return@forEach
                if (t == tag) {
                    show(f)
                    setMaxLifecycle(f, Lifecycle.State.RESUMED)
                } else {
                    hide(f)
                    setMaxLifecycle(f, Lifecycle.State.STARTED)
                }
            }
        }
    }

    private fun navIdFor(tag: String): Int = when (tag) {
        TAG_GARAGE -> R.id.nav_garage
        TAG_INTERCOM -> R.id.nav_intercom
        TAG_FRIENDS -> R.id.nav_friends
        TAG_PROFILE -> R.id.nav_profile
        else -> R.id.nav_map
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this) {
            if (binding.bottomNav.selectedItemId != R.id.nav_map) {
                binding.bottomNav.selectedItemId = R.id.nav_map
            } else {
                showExitDialog()
            }
        }
    }

    /**
     * Tombol Kembali di layar utama (Peta): tanya dulu. Tiga pilihan:
     *  - Tetap berjalan di latar : aplikasi dikirim ke latar, GPS/interkom/musik jalan terus.
     *  - Hentikan semua & keluar : semua service dihentikan lalu proses aplikasi dimatikan.
     *  - Batal                   : tetap di aplikasi.
     */
    private fun showExitDialog() {
        if (exitDialog?.isShowing == true) return
        val running = AppShutdown.anythingRunning()
        exitDialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.exit_title)
            .setMessage(if (running) R.string.exit_message_running else R.string.exit_message_idle)
            .setNeutralButton(R.string.exit_keep) { _, _ -> moveTaskToBack(true) }
            .setPositiveButton(R.string.exit_stop_all) { _, _ -> stopAllAndExit() }
            .setNegativeButton(R.string.exit_cancel, null)
            .show()
    }

    private fun stopAllAndExit() {
        Toast.makeText(this, R.string.exit_stopping, Toast.LENGTH_SHORT).show()
        AppShutdown.stopAll(this)
        AppShutdown.whenIdle {
            finishAndRemoveTask()
            // Layanan siaga (chat/undangan) dikecualikan: proses dibiarkan hidup agar notifikasi tetap masuk
            if (!com.turing.rider.util.AppSettings.liveAlerts(this)) AppShutdown.killProcessSoon()
        }
    }

    // ---------------------------------------------------------------- banner chat in-app

    private val hideBanner = Runnable {
        binding.chatBanner.animate()
            .translationY(-binding.chatBanner.height - 48f)
            .setDuration(200)
            .withEndAction { binding.chatBanner.isVisible = false }
            .start()
    }

    private fun observeChatBanner() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                ChatRepository.incoming.collect(::showChatBanner)
            }
        }
    }

    private var inviteDialog: androidx.appcompat.app.AlertDialog? = null

    private fun observeInvites() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                com.turing.rider.social.SocialDirectory.pendingInvite.collect { inv ->
                    inviteDialog?.dismiss()
                    inviteDialog = null
                    if (inv == null) return@collect
                    inviteDialog = MaterialAlertDialogBuilder(this@MainActivity)
                        .setTitle(R.string.social_invite_title)
                        .setMessage(getString(R.string.social_invite_msg, inv.fromName,
                            com.turing.rider.radar.RiderProfile.formatRoom(inv.room)))
                        .setCancelable(false)
                        .setPositiveButton(R.string.social_invite_join) { _, _ ->
                            com.turing.rider.social.SocialDirectory.acceptInvite(this@MainActivity, inv)
                        }
                        .setNegativeButton(R.string.social_invite_decline) { _, _ ->
                            com.turing.rider.social.SocialDirectory.dismissInvite()
                        }
                        .show()
                }
            }
        }
    }

    private fun observeGroupAlerts() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                com.turing.rider.social.GroupAlerts.banner.collect { a ->
                    showBanner(a.title, a.text, R.drawable.ic_rain, 10_000L) { }
                }
            }
        }
    }

    private fun showChatBanner(m: IncomingChat) {
        if (ChatRepository.activeChatId == m.friendId) return
        showBanner(m.callsign, m.text, R.drawable.ic_group, 4_000L) { openChat(m.friendId, m.callsign) }
    }

    private fun showBanner(title: String, text: String, icon: Int, durationMs: Long, onTap: () -> Unit) {
        with(binding) {
            bannerTitle.text = title
            bannerText.text = text
            bannerIcon.setImageResource(icon)
            bannerIcon.imageTintList = if (icon == R.drawable.ic_group) android.content.res.ColorStateList.valueOf(Color.WHITE) else null
            chatBanner.setOnClickListener {
                chatBanner.removeCallbacks(hideBanner)
                chatBanner.isVisible = false
                onTap()
            }
            chatBanner.removeCallbacks(hideBanner)
            chatBanner.animate().cancel()
            if (!chatBanner.isVisible) {
                chatBanner.isVisible = true
                chatBanner.translationY = -300f
            }
            chatBanner.animate().translationY(0f).setDuration(200).start()
            chatBanner.postDelayed(hideBanner, durationMs)
        }
    }

    private fun openChat(friendId: String, name: String) {
        binding.bottomNav.selectedItemId = R.id.nav_friends
        ChatSheet.show(supportFragmentManager, friendId, name)
    }

    private fun handleChatIntent(i: Intent?) {
        if (i == null) return
        val id = i.getStringExtra(ChatNotifier.EXTRA_FRIEND_ID) ?: return
        pendingChat = id to i.getStringExtra(ChatNotifier.EXTRA_FRIEND_NAME).orEmpty()
        i.removeExtra(ChatNotifier.EXTRA_FRIEND_ID)
    }

    private fun requestPermissionsIfNeeded() {
        val missing = PermissionHelper.missingPermissions(this)
        if (missing.isEmpty()) return

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.permission_title)
            .setMessage(R.string.permission_message)
            .setCancelable(false)
            .setPositiveButton(R.string.permission_allow) { _, _ ->
                permissionLauncher.launch(missing)
            }
            .setNegativeButton(R.string.permission_later, null)
            .show()
    }

    private fun showPermissionDeniedSnackbar() {
        Snackbar.make(binding.root, R.string.permission_denied, Snackbar.LENGTH_LONG)
            .setAction(R.string.action_settings) {
                startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.fromParts("package", packageName, null)
                    }
                )
            }
            .show()
    }

    companion object {
        private const val KEY_TAG = "current_tag"
        private const val TAG_MAP = "tag_map"
        private const val TAG_GARAGE = "tag_garage"
        private const val TAG_INTERCOM = "tag_intercom"
        private const val TAG_FRIENDS = "tag_friends"
        private const val TAG_PROFILE = "tag_profile"
        private val ALL_TAGS = listOf(TAG_MAP, TAG_GARAGE, TAG_INTERCOM, TAG_FRIENDS, TAG_PROFILE)
    }
}
