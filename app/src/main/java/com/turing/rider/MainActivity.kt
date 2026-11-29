package com.turing.rider

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.SystemBarStyle
import androidx.activity.addCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.commit
import androidx.lifecycle.Lifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.turing.rider.databinding.ActivityMainBinding
import com.turing.rider.ui.garage.GarageFragment
import com.turing.rider.ui.intercom.IntercomFragment
import com.turing.rider.ui.map.MapFragment
import com.turing.rider.util.PermissionHelper

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    /** Tag fragment yang sedang tampil; disimpan agar pulih setelah proses/Activity dibuat ulang. */
    private var currentTag = TAG_MAP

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
            showFragment(currentTag)
            binding.bottomNav.selectedItemId = navIdFor(currentTag)
        }

        setupBottomNav()
        setupBackNavigation()
        requestPermissionsIfNeeded()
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
        val garage = GarageFragment()
        val intercom = IntercomFragment()
        supportFragmentManager.commit {
            setReorderingAllowed(true)
            add(R.id.fragmentContainer, map, TAG_MAP)
            add(R.id.fragmentContainer, garage, TAG_GARAGE)
            add(R.id.fragmentContainer, intercom, TAG_INTERCOM)
            hide(garage)
            hide(intercom)
            setMaxLifecycle(map, Lifecycle.State.RESUMED)
            setMaxLifecycle(garage, Lifecycle.State.STARTED)
            setMaxLifecycle(intercom, Lifecycle.State.STARTED)
        }
    }

    private fun setupBottomNav() {
        binding.bottomNav.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_map -> showFragment(TAG_MAP)
                R.id.nav_garage -> showFragment(TAG_GARAGE)
                R.id.nav_intercom -> showFragment(TAG_INTERCOM)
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
        else -> R.id.nav_map
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this) {
            if (binding.bottomNav.selectedItemId != R.id.nav_map) {
                binding.bottomNav.selectedItemId = R.id.nav_map
            } else {
                finish()
            }
        }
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
        private val ALL_TAGS = listOf(TAG_MAP, TAG_GARAGE, TAG_INTERCOM)
    }
}
