package com.turing.rider.ui.map

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.LinearLayout
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.snackbar.Snackbar
import com.turing.rider.R
import com.turing.rider.databinding.FragmentMapBinding
import com.turing.rider.location.TrackingState
import com.turing.rider.navigation.NavState
import com.turing.rider.navigation.NavStatus
import com.turing.rider.navigation.SearchUi
import com.turing.rider.radar.Friend
import com.turing.rider.radar.RadarMode
import com.turing.rider.radar.RadarPalette
import com.turing.rider.radar.RadarState
import com.turing.rider.radar.RiderProfile
import com.turing.rider.service.IntercomService
import com.turing.rider.service.IntercomStateHolder
import com.turing.rider.service.IntercomStatus
import com.turing.rider.service.IntercomTransport
import com.turing.rider.ui.common.BackgroundSetupDialog
import com.turing.rider.ui.common.RoomCodeDialog
import com.turing.rider.util.AppSettings
import com.turing.rider.util.IdFormat
import com.turing.rider.util.PermissionHelper
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.overlay.CopyrightOverlay
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import kotlin.math.abs
import kotlin.math.ceil

/**
 * Layar peta. Semua panel dapat diciutkan supaya peta tetap terlihat:
 *  - pencarian: tombol bulat kecil, membuka kartu pencarian saat diketuk
 *  - dok bawah (BottomSheet): kecepatan ringkas; tarik/ketuk untuk GPS + Radar Rombongan
 *  - kartu navigasi: satu baris ringkas, ketuk untuk detail
 *  - tombol mata: mode fokus, menyembunyikan semua panel kecuali navigasi ringkas
 */
class MapFragment : Fragment() {

    private var _binding: FragmentMapBinding? = null
    private val binding get() = _binding!!

    private val viewModel: MapViewModel by viewModels()

    private lateinit var tripLine: Polyline
    private lateinit var routeCasing: Polyline
    private lateinit var routeLine: Polyline
    private lateinit var riderMarker: Marker
    private lateinit var sheetBehavior: BottomSheetBehavior<LinearLayout>
    private var destMarker: Marker? = null
    private val friendMarkers = HashMap<String, Marker>()
    private val friendMotions = HashMap<String, FriendMotion>() // id teman -> animasi gerak halus + dead reckoning
    private val friendIconKeys = HashMap<String, String>()
    private var lastCardFrameAt = 0L
    private val searchAdapter by lazy { PlaceAdapter(requireContext()) }
    private val friendIcons by lazy { FriendMarkerIcons(requireContext()) }

    private var arrowBase: Bitmap? = null
    private var lastBearing = -1f
    private var hasHeading = false

    private var followUser = true
    private var hasCentered = false
    private var renderedPoints = 0
    private var renderedTripId = -1
    private var renderedRouteVersion = -1
    private var fittedStartId = -1
    private var pickerMode = false
    private var pendingNav: Pair<GeoPoint, String>? = null
    private var radarIntercomAsked = false

    // Status panel
    private var searchExpanded = false
    private var navCompact = true
    private var focusMode = false
    private var selectedFriendId: String? = null
    private val sosAlerted = HashSet<String>()

    private val switchListener = CompoundButton.OnCheckedChangeListener { _, checked ->
        if (checked) tryStartTracking() else viewModel.stop()
    }
    private val radarListener = CompoundButton.OnCheckedChangeListener { _, checked -> onRadarSwitch(checked) }
    private val radarModeListener = CompoundButton.OnCheckedChangeListener { _, checked ->
        viewModel.radarSetInternetMode(checked)
    }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            if (result[Manifest.permission.ACCESS_FINE_LOCATION] == true) {
                tryStartTracking()
                if (!hasCentered) centerOnLastKnown()
                pendingNav?.let { (p, n) ->
                    pendingNav = null
                    viewModel.navigateTo(p, n)
                }
            } else {
                pendingNav = null
                showPermissionDenied()
            }
        }

    private val intercomPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (PermissionHelper.intercomMissing(requireContext()).isEmpty()) {
                IntercomService.start(requireContext())
            } else {
                snack(R.string.intercom_permission_needed, Snackbar.LENGTH_LONG).show()
            }
        }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        _binding = FragmentMapBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        RiderProfile.init(requireContext())
        setupMap()
        warmUpMapInBackground()
        setupPanels()
        setupSearch()
        setupRadar()
        setupSos()

        binding.switchGps.setOnCheckedChangeListener(switchListener)
        binding.btnResetTrip.setOnClickListener { viewModel.resetTrip() }
        binding.fabRecenter.setOnClickListener { recenter() }
        binding.btnStopNav.setOnClickListener { viewModel.stopNavigation() }
        binding.btnStopNavCompact.setOnClickListener { viewModel.stopNavigation() }

        renderedPoints = 0
        renderedTripId = -1
        renderedRouteVersion = -1
        hasCentered = false
        if (viewModel.state.value.lastLocation == null) centerOnLastKnown()

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { viewModel.state.collect(::render) }
                launch { viewModel.nav.collect(::renderNav) }
                launch { viewModel.radar.collect(::renderRadar) }
                launch { viewModel.search.collect(::renderSearch) }
                // Detik demi detik: "terakhir terlihat", status online/offline, jarak ke teman
                launch {
                    while (isActive) {
                        delay(1_000)
                        onTick()
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------- peta

    private fun setupMap() {
        val ctx = requireContext()
        // Konfigurasi cache osmdroid sudah diatur di TuringApp; pastikan UA + path cache tetap valid
        // (mis. proses dibuat ulang) sebelum MapView meminta tile pertama.
        Configuration.getInstance().apply {
            if (userAgentValue.isNullOrBlank()) userAgentValue = ctx.packageName
            if (osmdroidTileCache == null || !osmdroidTileCache.exists()) {
                osmdroidTileCache = File(ctx.filesDir, "osmdroid/tiles")
            }
        }
        with(binding.mapView) {
            setTileSource(TileSourceFactory.MAPNIK)
            setUseDataConnection(true) // unduh tile bila tidak ada di cache; cache disk dipakai lebih dulu
            setMultiTouchControls(true)
            isHorizontalMapRepetitionEnabled = false // tanpa pengulangan dunia: lebih sedikit tile diminta
            isVerticalMapRepetitionEnabled = false
            minZoomLevel = 3.0
            maxZoomLevel = 19.0
            isTilesScaledToDpi = true // teks peta lebih besar, terbaca di luar ruangan
            zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
            controller.setZoom(5.0)
            controller.setCenter(GeoPoint(-2.5, 118.0)) // Indonesia, sebelum ada lokasi

            // Pengguna menggeser peta -> berhenti mengikuti posisi
            setOnTouchListener { _, e ->
                if (e.action == MotionEvent.ACTION_MOVE) followUser = false
                false
            }
        }

        // Tekan lama di peta = pilih tujuan
        val events = object : MapEventsReceiver {
            override fun singleTapConfirmedHelper(p: GeoPoint?): Boolean {
                // Ketuk area kosong: tutup kartu teman dan lipat pencarian bila kosong
                if (selectedFriendId != null) {
                    closeFriendCard()
                    return true
                }
                return false
            }

            override fun longPressHelper(p: GeoPoint?): Boolean {
                if (p == null || pickerMode) return false
                confirmLongPress(p)
                return true
            }
        }
        binding.mapView.overlays.add(0, MapEventsOverlay(events))

        routeCasing = Polyline().apply {
            outlinePaint.color = ContextCompat.getColor(ctx, R.color.white)
            outlinePaint.strokeWidth = 24f
            outlinePaint.strokeCap = Paint.Cap.ROUND
            outlinePaint.strokeJoin = Paint.Join.ROUND
        }
        routeLine = Polyline().apply {
            outlinePaint.color = ContextCompat.getColor(ctx, R.color.turing_route)
            outlinePaint.strokeWidth = 14f
            outlinePaint.strokeCap = Paint.Cap.ROUND
            outlinePaint.strokeJoin = Paint.Join.ROUND
        }
        tripLine = Polyline().apply {
            outlinePaint.color = ContextCompat.getColor(ctx, R.color.turing_dark)
            outlinePaint.strokeWidth = 8f
        }
        riderMarker = Marker(binding.mapView).apply {
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            icon = ContextCompat.getDrawable(ctx, R.drawable.ic_rider_dot)
            setInfoWindow(null)
        }
        binding.mapView.overlays.add(routeCasing)
        binding.mapView.overlays.add(routeLine)
        binding.mapView.overlays.add(tripLine)
        binding.mapView.overlays.add(CopyrightOverlay(ctx).apply { setAlignBottom(false) })
    }

    /**
     * Pekerjaan persiapan peta yang tidak perlu main thread: folder cache tile + bitmap panah rider.
     * MapView sudah tampil dan mulai mengunduh tile sementara ini berjalan di Dispatchers.Default/IO.
     */
    private fun warmUpMapInBackground() {
        val appCtx = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.Default) {
            runCatching { Configuration.getInstance().osmdroidTileCache?.mkdirs() }
            val bmp = runCatching {
                val d = ContextCompat.getDrawable(appCtx, R.drawable.ic_rider_arrow) ?: return@runCatching null
                Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888).also {
                    d.setBounds(0, 0, 96, 96)
                    d.draw(Canvas(it))
                }
            }.getOrNull()
            if (bmp != null) withContext(Dispatchers.Main) { if (arrowBase == null) arrowBase = bmp }
        }
    }

    // ---------------------------------------------------------------- panel yang bisa diciutkan

    private fun setupPanels() {
        // Dok bawah (BottomSheet): tinggi ciut = kecepatan + jarak trip
        sheetBehavior = BottomSheetBehavior.from(binding.bottomSheet)
        sheetBehavior.addBottomSheetCallback(object : BottomSheetBehavior.BottomSheetCallback() {
            override fun onStateChanged(bottomSheet: View, newState: Int) = Unit

            override fun onSlide(bottomSheet: View, slideOffset: Float) {
                _binding?.ivChevron?.rotation = 180f * slideOffset.coerceIn(0f, 1f)
            }
        })
        binding.layoutSheetHeader.setOnClickListener {
            sheetBehavior.state = if (sheetBehavior.state == BottomSheetBehavior.STATE_EXPANDED) {
                BottomSheetBehavior.STATE_COLLAPSED
            } else {
                BottomSheetBehavior.STATE_EXPANDED
            }
        }

        // Pencarian: kolom selalu tampil di atas; tombol X menghapus teks + menutup daftar hasil
        binding.btnCollapseSearch.setOnClickListener { setSearchExpanded(false) }

        // Kartu navigasi: ketuk untuk beralih ringkas/lengkap
        binding.cardNav.setOnClickListener {
            navCompact = !navCompact
            renderNav(viewModel.nav.value)
        }

        // Mode fokus: sembunyikan semua panel, sisakan peta + navigasi ringkas
        binding.btnFocus.setOnClickListener { setFocusMode(!focusMode) }
        binding.btnCloseFriend.setOnClickListener { closeFriendCard() }
        binding.btnNavToFriend.setOnClickListener {
            val f = selectedFriend() ?: return@setOnClickListener
            beginNavigation(GeoPoint(f.lat, f.lon), f.name)
        }
    }

    /*
     * Kartu mengambang (navigasi, detail teman, konfirmasi pin) berada di [aboveSheet], yang di-anchor ke tepi atas
     * BottomSheet di XML (layout_anchor). CoordinatorLayout menghitung ulang posisinya tiap frame, jadi tidak ada
     * translationY/margin manual, dan tidak ada callback BottomSheet / toggle visibilitas kartu yang mengubah
     * layout params-nya. Bilah atas ([topBar]) tetap di-anchor ke top parent dan tidak pernah disentuh.
     * Baris tombol SOS/Sembunyikan/Lokasiku ([layoutControls]) adalah anak PERTAMA [aboveSheet] (rata kanan, di atas
     * kartu), jadi otomatis menempel tepat di atas dok kecepatan/jarak dan naik bila kartu muncul. Tidak ada kode posisi.
     */

    /** Tombol Sembunyikan/SOS/Lokasiku (di dalam aboveSheet) tidak boleh hilang oleh mode fokus, relayout, atau kembali dari tab lain. */
    private fun ensureControlsVisible() {
        val b = _binding ?: return
        b.aboveSheet.isVisible = true
        b.aboveSheet.alpha = 1f
        b.topBar.isVisible = true
        b.topBar.translationY = 0f
        b.aboveSheet.translationY = 0f // posisi ditentukan anchor XML, bukan translasi
        b.layoutControls.isVisible = true
        listOf(b.fabWeather, b.fabSos, b.btnFocus, b.fabRecenter).forEach { v ->
            v.isVisible = true
            v.alpha = 1f
            v.translationX = 0f
            v.translationY = 0f
        }
    }

    /** Snackbar selalu di atas tombol kontrol (tidak menutupinya). */
    private fun snack(text: CharSequence, duration: Int = Snackbar.LENGTH_LONG): Snackbar =
        Snackbar.make(binding.root, text, duration).also { it.setAnchorView(binding.aboveSheet) }

    private fun snack(@StringRes res: Int, duration: Int = Snackbar.LENGTH_LONG): Snackbar =
        snack(getString(res), duration)

    private fun setSearchExpanded(expand: Boolean) {
        searchExpanded = expand
        TransitionManager.beginDelayedTransition(binding.topBar, AutoTransition().setDuration(160))
        if (expand) {
            binding.etSearch.requestFocus()
            val imm = requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(binding.etSearch, InputMethodManager.SHOW_IMPLICIT)
        } else {
            binding.etSearch.text?.clear()
            binding.etSearch.clearFocus()
            viewModel.clearSearch()
            binding.layoutResults.isVisible = false
            hideKeyboard()
        }
    }

    private fun setFocusMode(on: Boolean) {
        focusMode = on
        TransitionManager.beginDelayedTransition(binding.topBar, AutoTransition().setDuration(160))
        if (on) {
            if (searchExpanded) setSearchExpanded(false)
            // Hanya kolom cari yang disembunyikan; SOS/Sembunyikan/Lokasiku tetap tampil (naik ke paling atas)
            binding.cardSearch.isVisible = false
            sheetBehavior.isHideable = true
            sheetBehavior.state = BottomSheetBehavior.STATE_HIDDEN
        } else {
            binding.cardSearch.isVisible = true
            sheetBehavior.isHideable = false
            sheetBehavior.state = BottomSheetBehavior.STATE_COLLAPSED
        }
        binding.btnFocus.setImageResource(if (on) R.drawable.ic_visibility else R.drawable.ic_visibility_off)
        binding.btnFocus.contentDescription =
            getString(if (on) R.string.panel_unfocus else R.string.panel_focus)
        renderNav(viewModel.nav.value)
        renderFriendCard()
        ensureControlsVisible() // mode fokus hanya menyembunyikan panel, bukan tombol kontrol
    }

    // ---------------------------------------------------------------- pencarian & pilih tujuan

    private fun setupSearch() {
        binding.lvResults.adapter = searchAdapter
        binding.lvResults.setOnItemClickListener { _, _, position, _ ->
            val place = searchAdapter.getItem(position) ?: return@setOnItemClickListener
            beginNavigation(place.point, place.name)
        }
        binding.etSearch.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                doSearch()
                true
            } else false
        }
        binding.btnSearch.setOnClickListener { doSearch() }
        binding.btnPickOnMap.setOnClickListener { enterPicker() }
        binding.btnConfirmPin.setOnClickListener { confirmPicker() }
        binding.btnCancelPin.setOnClickListener { exitPicker() }
    }

    private fun doSearch() {
        searchExpanded = true // izinkan daftar hasil tampil (lihat renderSearch)
        hideKeyboard()
        viewModel.search(binding.etSearch.text?.toString().orEmpty())
    }

    private fun renderSearch(s: SearchUi) {
        val b = binding
        b.layoutResults.isVisible = s.visible && searchExpanded
        b.tvSearchStatus.isVisible = s.loading || s.message != null
        b.tvSearchStatus.text = if (s.loading) getString(R.string.search_loading) else s.message
        b.lvResults.isVisible = s.results.isNotEmpty()
        searchAdapter.clear()
        searchAdapter.addAll(s.results)
    }

    private fun enterPicker() {
        pickerMode = true
        followUser = false
        setSearchExpanded(false)
        sheetBehavior.state = BottomSheetBehavior.STATE_COLLAPSED
        binding.ivPickerPin.isVisible = true
        binding.pinBar.isVisible = true
    }

    private fun exitPicker() {
        pickerMode = false
        binding.ivPickerPin.isVisible = false
        binding.pinBar.isVisible = false
    }

    private fun confirmPicker() {
        val c = binding.mapView.mapCenter
        exitPicker()
        beginNavigation(GeoPoint(c.latitude, c.longitude), getString(R.string.nav_dest_pin))
    }

    private fun confirmLongPress(p: GeoPoint) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.nav_longpress_title)
            .setMessage(R.string.nav_longpress_message)
            .setPositiveButton(R.string.nav_start) { _, _ ->
                beginNavigation(p, getString(R.string.nav_dest_pin))
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    /** Mulai navigasi ke [point]; meminta izin lokasi / GPS lebih dulu bila perlu. */
    private fun beginNavigation(point: GeoPoint, name: String) {
        hideKeyboard()
        if (searchExpanded) setSearchExpanded(false)
        val ctx = requireContext()
        val hasPermission = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (!hasPermission) {
            pendingNav = point to name
            tryStartTracking() // memunculkan permintaan izin
            return
        }
        if (!isGpsEnabled(ctx)) {
            showGpsOffDialog()
            return
        }
        if (!viewModel.state.value.isTracking) tryStartTracking()
        followUser = true
        viewModel.navigateTo(point, name)
    }

    // ---------------------------------------------------------------- navigasi (render)

    private fun renderNav(n: NavState) {
        val b = binding
        val compact = navCompact || focusMode
        b.layoutNavCompact.isVisible = compact
        b.layoutNavFull.isVisible = !compact

        when (n.status) {
            NavStatus.IDLE -> {
                b.cardNav.isVisible = false
                clearRoute()
            }
            NavStatus.LOADING -> {
                b.cardNav.isVisible = true
                b.tvNavCompact.setText(R.string.nav_calculating)
                b.tvNavDest.text = n.destinationName
                b.tvNavDistance.text = "…"
                b.tvNavEta.text = "…"
                b.tvNavEtaSub.text = getString(R.string.nav_calculating)
                b.tvNavHint.isVisible = false
                b.btnStopNav.setText(R.string.nav_stop)
            }
            NavStatus.ACTIVE -> {
                b.cardNav.isVisible = true
                val dist = IdFormat.distanceAuto(n.remainingMeters)
                val eta = IdFormat.clock(n.etaMillis)
                val dur = formatDuration(n.remainingSeconds)
                b.tvNavCompact.text = if (n.rerouting) getString(R.string.nav_rerouting)
                else getString(R.string.nav_compact_fmt, dist, eta, dur)
                b.tvNavDest.text = n.destinationName
                b.tvNavDistance.text = dist
                b.tvNavEta.text = eta
                b.tvNavEtaSub.text = getString(R.string.nav_eta_sub, dur)
                b.tvNavHint.isVisible = n.rerouting
                b.tvNavHint.setText(R.string.nav_rerouting)
                b.btnStopNav.setText(R.string.nav_stop)
                drawRoute(n)
            }
            NavStatus.ARRIVED -> {
                b.cardNav.isVisible = true
                b.tvNavCompact.setText(R.string.nav_arrived)
                b.tvNavDest.text = n.destinationName
                b.tvNavDistance.text = IdFormat.distanceAuto(0.0)
                b.tvNavEta.text = IdFormat.clock(System.currentTimeMillis())
                b.tvNavEtaSub.text = getString(R.string.nav_arrived)
                b.tvNavHint.isVisible = false
                b.btnStopNav.setText(R.string.nav_done)
            }
            NavStatus.ERROR -> {
                b.cardNav.isVisible = false
                clearRoute()
                n.message?.let { snack(it, Snackbar.LENGTH_LONG).show() }
                viewModel.consumeNavError()
            }
        }
        b.mapView.invalidate()
    }

    private fun drawRoute(n: NavState) {
        if (n.routeVersion != renderedRouteVersion) {
            renderedRouteVersion = n.routeVersion
            routeCasing.setPoints(ArrayList(n.route))
            routeLine.setPoints(ArrayList(n.route))

            val dest = n.destination
            if (dest != null) {
                val marker = destMarker ?: Marker(binding.mapView).apply {
                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                    icon = ContextCompat.getDrawable(requireContext(), R.drawable.ic_destination_pin)
                    binding.mapView.overlays.add(this)
                    destMarker = this
                }
                marker.position = dest
                marker.title = n.destinationName
            }

            // Navigasi baru: tampilkan seluruh rute sebentar, lalu ikuti posisi rider
            if (n.startId != fittedStartId && n.route.size >= 2) {
                fittedStartId = n.startId
                binding.mapView.zoomToBoundingBox(BoundingBox.fromGeoPoints(n.route), true, 140)
                binding.root.postDelayed({
                    if (_binding != null && viewModel.nav.value.status == NavStatus.ACTIVE) {
                        followUser = true
                        recenter()
                    }
                }, 2_500L)
            }
        }
    }

    private fun clearRoute() {
        if (renderedRouteVersion == -1 && destMarker == null) return
        renderedRouteVersion = -1
        fittedStartId = -1
        routeCasing.setPoints(ArrayList())
        routeLine.setPoints(ArrayList())
        destMarker?.let { binding.mapView.overlays.remove(it) }
        destMarker = null
    }

    private fun formatDuration(seconds: Double): String {
        val minutes = ceil(seconds / 60.0).toInt().coerceAtLeast(1)
        return if (minutes < 60) getString(R.string.nav_duration_min, minutes)
        else getString(R.string.nav_duration_hour_min, minutes / 60, minutes % 60)
    }

    // ---------------------------------------------------------------- radar rombongan

    private fun setupRadar() {
        binding.switchRadar.setOnCheckedChangeListener(radarListener)
        binding.switchRadarInternet.setOnCheckedChangeListener(radarModeListener)
        binding.btnRadarProfile.setOnClickListener { showProfileDialog() }
        binding.btnRadarAction.setOnClickListener {
            val r = viewModel.radar.value
            if (r.mode == RadarMode.INTERNET) RoomCodeDialog.show(requireContext()) else askStartIntercom()
        }
    }

    // ---------------------------------------------------------------- SOS

    private fun setupSos() {
        binding.fabWeather.setOnClickListener { com.turing.rider.ui.weather.WeatherSheet.show(childFragmentManager) }
        binding.fabSos.setOnClickListener {
            if (viewModel.radar.value.sosActive) confirmCancelSos()
            else snack(R.string.sos_hold_hint, Snackbar.LENGTH_SHORT).show()
        }
        binding.fabSos.setOnLongClickListener { activateSos(); true } // tahan = cegah salah tekan
    }

    private fun activateSos() {
        if (!viewModel.state.value.isTracking) tryStartTracking()
        viewModel.radarSetSos(true)
        binding.fabSos.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        val r = viewModel.radar.value
        if (r.mode == RadarMode.OFFLINE_P2P && !r.p2pLinkActive) askStartIntercom()
    }

    private fun confirmCancelSos() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.sos_cancel_title)
            .setMessage(R.string.sos_cancel_message)
            .setPositiveButton(R.string.sos_cancel_yes) { _, _ -> viewModel.radarSetSos(false) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun renderSos(r: RadarState) {
        val b = binding
        val red = ContextCompat.getColor(requireContext(), R.color.turing_error)
        val white = ContextCompat.getColor(requireContext(), R.color.white)
        // Hanya diubah saat status SOS berganti (hindari relayout tombol tiap emisi state)
        if (b.fabSos.tag != r.sosActive) {
            b.fabSos.tag = r.sosActive
            b.fabSos.setText(if (r.sosActive) R.string.sos_active else R.string.sos_button)
            b.fabSos.backgroundTintList = ColorStateList.valueOf(if (r.sosActive) red else white)
            b.fabSos.setTextColor(if (r.sosActive) white else red)
        }

        // Peringatan SOS dari teman (sekali per teman per sesi SOS)
        val sosIds = r.friends.filter { it.sos }.map { it.id }.toSet()
        r.friends.filter { it.sos && sosAlerted.add(it.id) }.forEach { f ->
            b.root.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            snack(getString(R.string.sos_friend_alert, f.name), Snackbar.LENGTH_LONG)
                .setAction(R.string.sos_show) { selectFriend(f.id) }.show()
        }
        sosAlerted.retainAll(sosIds)
    }

    private fun onRadarSwitch(on: Boolean) {
        viewModel.radarSetEnabled(on)
        if (!on) {
            radarIntercomAsked = false
            return
        }
        // Radar butuh posisi GPS
        if (!viewModel.state.value.isTracking) tryStartTracking()
        maybeAskBackgroundLocation() // radar adalah alasan utama butuh lokasi di latar belakang
        val r = viewModel.radar.value
        if (r.mode == RadarMode.OFFLINE_P2P && !r.p2pLinkActive && !radarIntercomAsked) {
            radarIntercomAsked = true
            askStartIntercom()
        }
    }

    private fun askStartIntercom() {
        val s = IntercomStateHolder.state.value
        // Mode Offline butuh koneksi P2P; interkom yang sedang memakai Internet tidak membukanya
        if (s.status == IntercomStatus.ACTIVE && s.transport == IntercomTransport.INTERNET) {
            snack(R.string.radar_need_p2p_intercom, Snackbar.LENGTH_LONG).show()
            return
        }
        // Interkom Hotspot (LAN Only) sudah membuka tautan lokal yang dipakai radar offline
        if (s.status != IntercomStatus.OFF && s.transport == IntercomTransport.HOTSPOT) return
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.radar_dialog_title)
            .setMessage(R.string.radar_dialog_message)
            .setPositiveButton(R.string.radar_dialog_yes) { _, _ ->
                val ctx = requireContext()
                IntercomStateHolder.setTransport(IntercomTransport.P2P)
                RiderProfile.setInternetIntercom(false)
                RiderProfile.setHotspotIntercom(false)
                if (PermissionHelper.intercomMissing(ctx).isEmpty()) {
                    IntercomService.start(ctx)
                } else {
                    intercomPermissionLauncher.launch(PermissionHelper.missingPermissions(ctx))
                }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    /** Dialog nama tampilan (mis. "Budi - Vario") + pilihan warna marker. Tersimpan & dikirim ke rombongan. */
    private fun showProfileDialog() {
        val ctx = requireContext()
        val content = layoutInflater.inflate(R.layout.dialog_rider_profile, null)
        val nameEdit = content.findViewById<EditText>(R.id.etProfileName)
        val colorRow = content.findViewById<LinearLayout>(R.id.colorRow)
        nameEdit.setText(RiderProfile.name.value)
        nameEdit.setSelection(nameEdit.text.length)

        var selected = RiderProfile.color.value
        val density = resources.displayMetrics.density
        val size = (38 * density).toInt()
        val gap = (10 * density).toInt()

        fun buildSwatches() {
            colorRow.removeAllViews()
            RadarPalette.COLORS.forEach { c ->
                val swatch = View(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams(size, size).apply { marginEnd = gap }
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(c)
                        if (c == selected) {
                            setStroke((3 * density).toInt(), ContextCompat.getColor(ctx, R.color.turing_dark))
                        } else {
                            setStroke((1 * density).toInt(), ContextCompat.getColor(ctx, R.color.turing_outline))
                        }
                    }
                    contentDescription = getString(R.string.radar_profile_color)
                    setOnClickListener {
                        selected = c
                        buildSwatches()
                    }
                }
                colorRow.addView(swatch)
            }
        }
        buildSwatches()

        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.radar_profile_title)
            .setView(content)
            .setPositiveButton(R.string.radar_room_save) { _, _ ->
                if (!RiderProfile.setProfile(nameEdit.text.toString(), selected)) {
                    snack(R.string.radar_profile_invalid, Snackbar.LENGTH_LONG).show()
                }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun renderRadar(r: RadarState) {
        val b = binding
        renderSos(r)

        setSwitchSilently(b.switchRadar, r.enabled, radarListener)
        setSwitchSilently(b.switchRadarInternet, r.mode == RadarMode.INTERNET, radarModeListener)

        b.layoutRadarMode.isVisible = r.enabled
        b.tvRadarModeHint.setText(
            if (r.mode == RadarMode.INTERNET) R.string.radar_mode_hint_internet else R.string.radar_mode_hint_p2p
        )
        b.btnRadarProfile.text = getString(R.string.radar_profile_button, r.displayName)

        // Tombol aksi: kode rombongan (internet) atau nyalakan Interkom (offline tanpa koneksi)
        when {
            !r.enabled -> b.btnRadarAction.isVisible = false
            r.mode == RadarMode.INTERNET -> {
                b.btnRadarAction.isVisible = true
                b.btnRadarAction.text = getString(R.string.radar_room_button, r.roomCode)
            }
            !r.p2pLinkActive -> {
                b.btnRadarAction.isVisible = true
                b.btnRadarAction.setText(R.string.radar_btn_start_intercom)
            }
            else -> b.btnRadarAction.isVisible = false
        }

        val now = System.currentTimeMillis()
        val online = r.friends.count { it.isOnline(now) }
        b.tvRadarStatus.text = when {
            !r.enabled -> getString(R.string.radar_off_hint)
            r.mode == RadarMode.INTERNET && !r.serverConfigured -> getString(R.string.radar_server_missing)
            r.mode == RadarMode.OFFLINE_P2P && !r.p2pLinkActive -> getString(R.string.radar_offline_need_link)
            r.error != null -> r.error
            r.friends.isEmpty() -> getString(R.string.radar_searching)
            else -> {
                var text = getString(R.string.radar_friends_count, online)
                nearestMeters(r)?.let { text += getString(R.string.radar_nearest, IdFormat.distanceAuto(it)) }
                text
            }
        }

        // Lencana jumlah teman online di header dok (terlihat walau dok diciutkan)
        b.tvFriendsBadge.isVisible = r.enabled
        b.tvFriendsBadge.text = online.toString()

        syncFriendMarkers(r)
        renderFriendCard()
        b.mapView.invalidate()
    }

    private fun nearestMeters(r: RadarState): Double? {
        val me = viewModel.state.value.lastLocation ?: return null
        val out = FloatArray(1)
        return r.friends.minOfOrNull { f ->
            Location.distanceBetween(me.latitude, me.longitude, f.lat, f.lon, out)
            out[0].toDouble()
        }
    }

    /** Satu marker per teman: nama + warna di dalam ikon; ketuk untuk detail langsung. */
    private fun syncFriendMarkers(r: RadarState) {
        val map = binding.mapView
        val seen = HashSet<String>()
        val now = System.currentTimeMillis()
        r.friends.forEach { f ->
            seen += f.id
            val marker = friendMarkers.getOrPut(f.id) {
                val id = f.id
                Marker(map).apply {
                    setInfoWindow(null) // detail ditampilkan di kartu teman, bukan balon bawaan
                    setOnMarkerClickListener { _, _ ->
                        selectFriend(id)
                        true
                    }
                    map.overlays.add(this)
                }
            }
            val online = f.isOnline(now)
            // Fix baru: geser halus dari posisi tampil saat ini (bukan teleport); lihat FriendMotion
            val fid = f.id
            friendMotions.getOrPut(fid) { FriendMotion(marker, map) { onFriendFrame(fid) } }.onFix(f, online)

            val selected = f.id == selectedFriendId
            val bearing = if (online) f.bearing else -1f
            val key = "${f.name}|${f.color}|$online|$selected|${if (bearing >= 0f) (bearing / 15f).toInt() else -1}|${f.sos}"
            if (friendIconKeys[f.id] != key) {
                friendIconKeys[f.id] = key
                val icon = friendIcons.icon(f.name, f.color, online, selected, bearing, f.sos)
                marker.icon = icon.drawable
                marker.setAnchor(Marker.ANCHOR_CENTER, icon.anchorY)
            }
            // SOS berkedip tiap detik (onTick sudah memanggil fungsi ini)
            marker.alpha = if (f.sos && (now / 1000) % 2 == 0L) 0.45f else 1f
        }
        friendMarkers.keys.filter { it !in seen }.forEach { id ->
            friendMotions.remove(id)?.cancel()
            friendMarkers.remove(id)?.let { map.overlays.remove(it) }
            friendIconKeys.remove(id)
        }
    }

    /** Dipanggil tiap frame animasi: kartu teman terpilih ikut diperbarui live (maks. ~4x/detik). */
    private fun onFriendFrame(id: String) {
        if (id != selectedFriendId) return
        val nowE = SystemClock.elapsedRealtime()
        if (nowE - lastCardFrameAt < CARD_REFRESH_MS) return
        lastCardFrameAt = nowE
        renderFriendCard()
    }

    private fun selectedFriend(): Friend? {
        val id = selectedFriendId ?: return null
        return viewModel.radar.value.friends.firstOrNull { it.id == id }
    }

    private fun selectFriend(id: String) {
        selectedFriendId = id
        followUser = false
        selectedFriend()?.let { binding.mapView.controller.animateTo(GeoPoint(it.lat, it.lon)) }
        syncFriendMarkers(viewModel.radar.value)
        renderFriendCard()
        binding.mapView.invalidate()
    }

    private fun closeFriendCard() {
        selectedFriendId = null
        syncFriendMarkers(viewModel.radar.value)
        renderFriendCard()
        binding.mapView.invalidate()
    }

    /** Detail langsung teman terpilih: status online/offline, kecepatan, terakhir terlihat, jarak. */
    private fun renderFriendCard() {
        val b = _binding ?: return
        val f = if (focusMode) null else selectedFriend()
        if (f == null) {
            b.cardFriend.isVisible = false
            // Teman hilang dari radar (mis. radar dimatikan) -> lepaskan pilihan
            if (!focusMode && selectedFriendId != null && selectedFriend() == null) selectedFriendId = null
            return
        }
        val now = System.currentTimeMillis()
        val online = f.isOnline(now)
        b.cardFriend.isVisible = true
        b.viewFriendColor.backgroundTintList = ColorStateList.valueOf(f.color)
        b.tvFriendName.text = f.name

        val via = getString(if (f.viaP2p) R.string.friend_via_p2p else R.string.friend_via_internet)
        b.tvFriendStatus.text = getString(
            if (online) R.string.friend_status_online else R.string.friend_status_offline, via
        )
        b.tvFriendStatus.setTextColor(
            ContextCompat.getColor(requireContext(), if (online) R.color.turing_primary else R.color.turing_text_secondary)
        )
        if (f.sos) {
            b.tvFriendStatus.text = getString(R.string.sos_friend_status, via)
            b.tvFriendStatus.setTextColor(ContextCompat.getColor(requireContext(), R.color.turing_error))
        }
        b.tvFriendSpeed.text = getString(
            if (online) R.string.friend_speed else R.string.friend_speed_last, f.speedKmh
        )
        b.tvFriendSeen.text = getString(
            R.string.friend_last_seen, IdFormat.clockSeconds(f.updatedAt), relativeAgo(now - f.updatedAt)
        )

        val me = viewModel.state.value.lastLocation
        if (me != null) {
            val out = FloatArray(1)
            val motion = friendMotions[f.id] // posisi yang sedang tampil di peta (ikut bergerak), bukan fix terakhir
            val lat = motion?.shownLat ?: f.lat
            val lon = motion?.shownLon ?: f.lon
            Location.distanceBetween(me.latitude, me.longitude, lat, lon, out)
            b.tvFriendDistance.isVisible = true
            b.tvFriendDistance.text = getString(R.string.friend_distance, IdFormat.distanceAuto(out[0].toDouble()))
        } else {
            b.tvFriendDistance.isVisible = false
        }
    }

    private fun relativeAgo(ms: Long): String {
        val sec = (ms / 1000).toInt().coerceAtLeast(0)
        return when {
            sec < 5 -> getString(R.string.friend_ago_now)
            sec < 60 -> getString(R.string.friend_ago_sec, sec)
            sec < 3600 -> getString(R.string.friend_ago_min, sec / 60)
            else -> getString(R.string.friend_ago_hour, sec / 3600)
        }
    }

    private fun onTick() {
        if (_binding == null) return
        val r = viewModel.radar.value
        if (r.friends.isNotEmpty()) {
            syncFriendMarkers(r)
            binding.mapView.invalidate()
        }
        renderFriendCard()
    }

    // ---------------------------------------------------------------- render GPS

    private fun render(s: TrackingState) {
        binding.tvSpeed.text = s.speedKmh.toString()
        binding.tvTripDistance.text = IdFormat.distanceKm(s.tripMeters)
        binding.tvMaxSpeed.text = getString(R.string.map_max_speed, s.maxSpeedKmh)
        binding.tvGpsStatus.setText(
            when {
                !s.isTracking -> R.string.gps_status_off
                s.lastLocation == null -> R.string.map_status_searching
                else -> R.string.gps_status_on
            }
        )
        setSwitchSilently(binding.switchGps, s.isTracking, switchListener)
        binding.mapView.keepScreenOn = s.isTracking && AppSettings.keepScreenOn(binding.root.context)

        renderTrip(s)
        s.lastLocation?.let { renderPosition(it) }
        binding.mapView.invalidate()
    }

    private fun renderTrip(s: TrackingState) {
        val pts = viewModel.points
        if (s.tripId != renderedTripId || pts.size < renderedPoints) {
            tripLine.setPoints(ArrayList(pts))
        } else {
            for (i in renderedPoints until pts.size) tripLine.addPoint(pts[i])
        }
        renderedTripId = s.tripId
        renderedPoints = pts.size
    }

    private fun renderPosition(loc: Location) {
        val gp = GeoPoint(loc.latitude, loc.longitude)
        riderMarker.position = gp
        if (!binding.mapView.overlays.contains(riderMarker)) {
            binding.mapView.overlays.add(riderMarker)
        }
        updateHeadingIcon(loc)
        if (!hasCentered) {
            binding.mapView.controller.setZoom(17.0)
            binding.mapView.controller.setCenter(gp)
            hasCentered = true
        } else if (followUser && !pickerMode) {
            binding.mapView.controller.animateTo(gp)
        }
    }

    /** Marker berubah jadi panah yang menghadap arah gerak saat rider bergerak. */
    private fun updateHeadingIcon(loc: Location) {
        if (loc.hasBearing() && loc.hasSpeed() && loc.speed > 1.0f) {
            if (!hasHeading || lastBearing < 0f || abs(loc.bearing - lastBearing) >= 3f) {
                hasHeading = true
                lastBearing = loc.bearing
                riderMarker.icon = BitmapDrawable(resources, rotatedArrow(loc.bearing))
            }
        }
    }

    private fun rotatedArrow(bearing: Float): Bitmap {
        val base = arrowBase ?: renderVector(R.drawable.ic_rider_arrow, 96).also { arrowBase = it }
        val out = Bitmap.createBitmap(base.width, base.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.rotate(bearing, base.width / 2f, base.height / 2f)
        canvas.drawBitmap(base, 0f, 0f, null)
        return out
    }

    private fun renderVector(res: Int, sizePx: Int): Bitmap {
        val d = requireNotNull(ContextCompat.getDrawable(requireContext(), res))
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, sizePx, sizePx)
        d.draw(Canvas(bmp))
        return bmp
    }

    // ---------------------------------------------------------------- pelacakan GPS

    private fun tryStartTracking() {
        val ctx = requireContext()
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) {
            setSwitchSilently(binding.switchGps, false, switchListener)
            permissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
            return
        }
        if (!isGpsEnabled(ctx)) {
            setSwitchSilently(binding.switchGps, false, switchListener)
            showGpsOffDialog()
            return
        }
        followUser = true
        if (!viewModel.start()) {
            setSwitchSilently(binding.switchGps, false, switchListener)
        } else {
            maybeAskBackgroundLocation()
        }
    }

    /** Satu dialog daftar periksa (izin lokasi latar, baterai, Hemat Data, autostart); maks. sekali sehari, tidak memblokir. */
    private fun maybeAskBackgroundLocation() {
        BackgroundSetupDialog.showIfNeeded(requireContext(), parentFragmentManager)
    }

    private fun isGpsEnabled(ctx: Context): Boolean {
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        return LocationManagerCompat.isLocationEnabled(lm)
    }

    private fun recenter() {
        followUser = true
        val loc = viewModel.state.value.lastLocation
        if (loc != null) {
            binding.mapView.controller.animateTo(GeoPoint(loc.latitude, loc.longitude), 17.0, 400L)
        } else {
            viewModel.fetchLastKnown { l ->
                val b = _binding ?: return@fetchLastKnown
                if (l != null) {
                    b.mapView.controller.animateTo(GeoPoint(l.latitude, l.longitude), 17.0, 400L)
                } else {
                    snack(R.string.map_no_location, Snackbar.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun centerOnLastKnown() {
        viewModel.fetchLastKnown { l ->
            val b = _binding ?: return@fetchLastKnown
            if (l != null && !hasCentered && viewModel.state.value.lastLocation == null) {
                b.mapView.controller.setZoom(15.0)
                b.mapView.controller.setCenter(GeoPoint(l.latitude, l.longitude))
            }
        }
    }

    private fun setSwitchSilently(
        sw: MaterialSwitch,
        checked: Boolean,
        listener: CompoundButton.OnCheckedChangeListener
    ) {
        if (sw.isChecked == checked) return
        sw.setOnCheckedChangeListener(null)
        sw.isChecked = checked
        sw.setOnCheckedChangeListener(listener)
    }

    private fun hideKeyboard() {
        val b = _binding ?: return
        val imm = requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(b.etSearch.windowToken, 0)
        b.etSearch.clearFocus()
    }

    private fun showGpsOffDialog() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.gps_off_title)
            .setMessage(R.string.gps_off_message)
            .setPositiveButton(R.string.gps_open_settings) { _, _ ->
                startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun showPermissionDenied() {
        setSwitchSilently(binding.switchGps, false, switchListener)
        snack(R.string.map_permission_needed, Snackbar.LENGTH_LONG)
            .setAction(R.string.action_settings) {
                startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.fromParts("package", requireContext().packageName, null)
                    }
                )
            }
            .show()
    }

    // ---------------------------------------------------------------- lifecycle MapView

    override fun onResume() {
        super.onResume()
        binding.mapView.onResume()
        ensureControlsVisible()
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden) _binding?.root?.post { ensureControlsVisible() }
    }

    override fun onPause() {
        binding.mapView.onPause()
        super.onPause()
    }

    override fun onDestroyView() {
        friendMotions.values.forEach { it.cancel() } // hentikan semua ValueAnimator sebelum view dilepas
        friendMotions.clear()
        binding.mapView.onDetach()
        friendMarkers.clear()
        friendIconKeys.clear()
        destMarker = null
        super.onDestroyView()
        _binding = null
    }

    private companion object {
        const val CARD_REFRESH_MS = 250L
    }
}
