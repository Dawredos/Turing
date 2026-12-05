package com.turing.rider.ui.profile

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.Manifest
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.chip.Chip
import com.google.android.material.snackbar.Snackbar
import com.turing.rider.R
import com.turing.rider.data.FriendEntity
import com.turing.rider.data.TripStats
import com.turing.rider.data.TuringDatabase
import com.turing.rider.databinding.FragmentProfileBinding
import com.turing.rider.ui.common.BackgroundSetupDialog
import com.turing.rider.ui.settings.SettingsActivity
import com.turing.rider.util.BackgroundLocationPermission
import com.turing.rider.util.BatteryOptimizationHelper
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.Locale

class ProfileFragment : Fragment() {
    private var _b: FragmentProfileBinding? = null
    private val b get() = _b!!
    private val tripAdapter = TripAdapter()
    private val idr = Locale("id", "ID")

    private val backgroundLocationLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val v = _b ?: return@registerForActivityResult
            renderBackgroundAccess()
            Snackbar.make(
                v.root, if (granted) R.string.bg_loc_granted_info else R.string.bg_loc_denied_info, Snackbar.LENGTH_LONG
            ).show()
        }

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View =
        FragmentProfileBinding.inflate(i, c, false).also { _b = it }.root

    override fun onDestroyView() { _b = null; super.onDestroyView() }

    override fun onResume() {
        super.onResume()
        // Tab ini disembunyikan/ditampilkan (bukan dibuat ulang): segarkan status tiap kembali, mis. dari halaman pengaturan
        if (_b != null) renderBackgroundAccess()
    }

    override fun onViewCreated(v: View, s: Bundle?) {
        bindEmergency()
        bindBackgroundAccess()
        b.btnMyProfile.setOnClickListener { com.turing.rider.ui.friends.MyProfileDialog.show(parentFragmentManager) }
        b.btnSettings.setOnClickListener {
            startActivity(Intent(requireContext(), SettingsActivity::class.java))
        }
        b.rvTrips.layoutManager = LinearLayoutManager(requireContext())
        b.rvTrips.adapter = tripAdapter

        val db = TuringDatabase.get(requireContext())
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    db.tripDao().observeRecent(20).collect {
                        tripAdapter.submitList(it)
                        b.tvTripsEmpty.isVisible = it.isEmpty()
                    }
                }
                launch {
                    combine(db.tripDao().observeStats(), db.friendDao().observeAll()) { st, fr -> st to fr }
                        .collect { (st, fr) -> renderStats(st, fr) }
                }
            }
        }
    }

    private fun bindEmergency() {
        val p = requireContext().getSharedPreferences("myturing_emergency", Context.MODE_PRIVATE)
        b.etBlood.setAdapter(ArrayAdapter(requireContext(), android.R.layout.simple_list_item_1, resources.getStringArray(R.array.blood_types)))
        b.etBlood.setText(p.getString("blood", ""), false)
        b.etSos1Name.setText(p.getString("sos1_name", ""))
        b.etSos1Phone.setText(p.getString("sos1_phone", ""))
        b.etSos2Name.setText(p.getString("sos2_name", ""))
        b.etSos2Phone.setText(p.getString("sos2_phone", ""))
        b.etMedical.setText(p.getString("medical", ""))
        b.btnSaveEmergency.setOnClickListener {
            p.edit()
                .putString("sos1_name", b.etSos1Name.str()).putString("sos1_phone", b.etSos1Phone.str())
                .putString("sos2_name", b.etSos2Name.str()).putString("sos2_phone", b.etSos2Phone.str())
                .putString("blood", b.etBlood.str()).putString("medical", b.etMedical.str())
                .apply()
            Snackbar.make(b.root, R.string.profile_saved, Snackbar.LENGTH_SHORT).show()
        }
    }

    /** Izin lokasi latar belakang + pengecualian baterai. Keduanya HANYA dijalankan saat tombol ditekan. */
    private fun bindBackgroundAccess() {
        b.btnBgLocation.setOnClickListener {
            val ctx = requireContext()
            if (!BackgroundLocationPermission.hasFine(ctx)) {
                Snackbar.make(b.root, R.string.map_permission_needed, Snackbar.LENGTH_LONG).show()
                return@setOnClickListener
            }
            BackgroundLocationPermission.showRationale(ctx) {
                backgroundLocationLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            }
        }
        b.btnBgBattery.setOnClickListener {
            if (!BatteryOptimizationHelper.requestIgnore(requireContext())) {
                Snackbar.make(b.root, R.string.profile_bg_battery_failed, Snackbar.LENGTH_LONG).show()
            }
        }
        b.btnBgChecklist.setOnClickListener { BackgroundSetupDialog.show(parentFragmentManager) }
        renderBackgroundAccess()
    }

    private fun renderBackgroundAccess() {
        val ctx = context ?: return
        val granted = BackgroundLocationPermission.isGranted(ctx)
        b.tvBgLocStatus.setText(
            when {
                !BackgroundLocationPermission.isApplicable() -> R.string.profile_bg_loc_na
                granted -> R.string.profile_bg_loc_granted
                else -> R.string.profile_bg_loc_denied
            }
        )
        b.btnBgLocation.isVisible = !granted
        val ignoring = BatteryOptimizationHelper.isIgnoring(ctx)
        b.tvBgBatteryStatus.setText(if (ignoring) R.string.profile_bg_battery_ok else R.string.profile_bg_battery_on)
        b.btnBgBattery.isVisible = !ignoring
    }

    private fun TextView.str() = text?.toString()?.trim().orEmpty()

    private fun renderStats(st: TripStats, friends: List<FriendEntity>) {
        val ctx = requireContext()
        b.tvStatDistance.text = String.format(idr, "%.1f km", st.distanceM / 1000.0)
        b.tvStatTrips.text = st.trips.toString()
        b.tvStatTime.text = formatDuration(ctx, st.durationMs)
        b.tvStatTopSpeed.text = getString(R.string.stat_speed_fmt, st.maxSpeed)

        val km = st.distanceM / 1000.0
        val badges = listOf(
            R.string.ach_first_trip to (st.trips >= 1),
            R.string.ach_ten_trips to (st.trips >= 10),
            R.string.ach_100km to (km >= 100),
            R.string.ach_1000km to (km >= 1000),
            R.string.ach_first_friend to friends.isNotEmpty(),
            R.string.ach_squad to (friends.size >= 5)
        )
        b.chipAchievements.removeAllViews()
        badges.forEach { (label, unlocked) ->
            b.chipAchievements.addView(Chip(ctx).apply {
                setText(label); isClickable = false; isCheckable = false; alpha = if (unlocked) 1f else 0.4f
                if (unlocked) chipBackgroundColor = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.turing_primary_container))
            })
        }
    }
}
