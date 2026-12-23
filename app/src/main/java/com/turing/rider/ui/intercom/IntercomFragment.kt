package com.turing.rider.ui.intercom

import android.graphics.Color
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import com.turing.rider.awareness.Announcer
import com.turing.rider.awareness.AwarenessPrefs
import com.turing.rider.awareness.QualityLevel
import android.widget.EditText
import android.widget.FrameLayout
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.chip.Chip
import com.google.android.material.tabs.TabLayout
import com.turing.rider.music.MusicShare
import com.turing.rider.service.MusicPlaylists
import com.turing.rider.service.Playlist
import android.content.Intent
import com.turing.rider.ui.common.BackgroundSetupDialog
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
import android.widget.Toast
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.slider.Slider
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.turing.rider.R
import com.turing.rider.audio.AudioRouting
import com.turing.rider.audio.BoostScale
import com.turing.rider.audio.RouteKind
import com.turing.rider.audio.ScoPhase
import com.turing.rider.audio.RouteOption
import com.turing.rider.audio.RoutingState
import com.turing.rider.audio.Unavailable
import com.turing.rider.databinding.FragmentIntercomBinding
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.turing.rider.hotspot.HotspotPhase
import com.turing.rider.hotspot.HotspotRole
import com.turing.rider.hotspot.HotspotSession
import com.turing.rider.hotspot.HsPairing
import com.turing.rider.service.IntercomService
import com.turing.rider.service.IntercomState
import com.turing.rider.service.IntercomStateHolder
import com.turing.rider.service.IntercomStatus
import com.turing.rider.service.IntercomTransport
import com.turing.rider.service.MusicService
import com.turing.rider.service.PlaybackMode
import com.turing.rider.service.MusicState
import com.turing.rider.service.MusicStateHolder
import com.turing.rider.service.Track
import com.turing.rider.radar.RiderProfile
import com.turing.rider.ui.common.RoomCodeDialog
import com.turing.rider.radar.RadarConfig
import com.turing.rider.util.PermissionHelper
import com.turing.rider.voice.AudioQualityMode
import com.turing.rider.voice.NetStatus
import kotlinx.coroutines.launch

class IntercomFragment : Fragment() {

    private var _binding: FragmentIntercomBinding? = null
    private val binding get() = _binding!!

    /** true saat UI sedang menyalin state ke widget, supaya listener tidak ikut terpicu. */
    private var syncing = false

    /** true saat pengguna sedang menggeser bilah posisi lagu (jangan ditimpa update dari service). */
    private var seeking = false

    private val musicPicker =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNullOrEmpty()) return@registerForActivityResult
            val tracks = uris.map { uri ->
                try {
                    requireContext().contentResolver.takePersistableUriPermission(
                        uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                } catch (_: SecurityException) { /* tetap coba putar; izin sementara masih berlaku */ }
                Track(uri.toString(), displayName(uri))
            }
            // Tambah ke perpustakaan; jika belum ada yang diputar, mulai dari lagu baru pertama
            val before = MusicStateHolder.state.value
            val added = MusicStateHolder.addTracks(tracks)
            if (added > 0 && !before.active) MusicService.playIndex(requireContext(), before.queue.size)
            Snackbar.make(binding.root, getString(R.string.music_added, added), Snackbar.LENGTH_SHORT).show()
        }

    /** Tambah lagu ke playlist yang sedang dipilih (tidak mengubah antrean yang sedang diputar). */
    private val playlistPicker =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            val id = selectedPlaylistId
            if (uris.isNullOrEmpty() || id == null || _binding == null) return@registerForActivityResult
            val tracks = uris.map { uri ->
                try {
                    requireContext().contentResolver.takePersistableUriPermission(
                        uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                } catch (_: SecurityException) { /* izin sementara masih berlaku */ }
                Track(uri.toString(), displayName(uri))
            }
            val added = MusicPlaylists.addTracks(id, tracks)
            Snackbar.make(binding.root, getString(R.string.music_added, added), Snackbar.LENGTH_SHORT).show()
        }

    /** Playlist yang sedang ditampilkan di tab Musik, dan tab yang terakhir dibuka (bertahan saat tab bawah berpindah). */
    private var selectedPlaylistId: String? = null
    private var currentPanel = 0
    private val trackAdapter = PlaylistTrackAdapter(
        onPlay = { i -> playPlaylistFrom(i) },
        onRemove = { uri -> selectedPlaylistId?.let { MusicPlaylists.removeTrack(it, uri) } }
    )

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (PermissionHelper.intercomMissing(requireContext()).isEmpty()) {
                IntercomService.start(requireContext())
            } else {
                setSwitchChecked(false)
                Snackbar.make(binding.root, R.string.intercom_permission_needed, Snackbar.LENGTH_LONG)
                    .setAction(R.string.action_settings) {
                        startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                data = Uri.fromParts("package", requireContext().packageName, null)
                            }
                        )
                    }
                    .show()
            }
        }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        _binding = FragmentIntercomBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        // Master ON/OFF
        binding.switchIntercom.setOnCheckedChangeListener { _, isChecked ->
            if (syncing) return@setOnCheckedChangeListener
            if (isChecked) turnOn() else IntercomService.stop(requireContext())
        }

        // Mode koneksi: P2P offline atau Internet (WebRTC P2P). Hanya bisa diganti saat interkom mati.
        RiderProfile.init(requireContext())
        IntercomStateHolder.setTransport(
            when {
                RiderProfile.internetIntercom.value -> IntercomTransport.INTERNET
                RiderProfile.hotspotIntercom.value -> IntercomTransport.HOTSPOT
                else -> IntercomTransport.P2P
            }
        )
        binding.switchInternetMode.setOnCheckedChangeListener { _, isChecked ->
            if (syncing) return@setOnCheckedChangeListener
            RiderProfile.setInternetIntercom(isChecked)
            if (isChecked) RiderProfile.setHotspotIntercom(false) // Internet dan Hotspot saling eksklusif
            IntercomStateHolder.setTransport(if (isChecked) IntercomTransport.INTERNET else IntercomTransport.P2P)
        }
        setupHotspot()
        setupAwareness()
        AudioRouting.init(requireContext())
        AudioRouting.refresh()
        // Ganti/buat kode saat Interkom Internet aktif -> sambung ulang ke ruang baru
        binding.btnIntercomRoom.setOnClickListener {
            RoomCodeDialog.show(requireContext()) { IntercomService.retryNet(requireContext()) }
        }
        binding.btnNetRetry.setOnClickListener { IntercomService.retryNet(requireContext()) }

        // Mode kualitas audio (menggantikan "hemat data"): HD Real-Time atau Stabil / Anti-Lag
        IntercomStateHolder.setAudioMode(RiderProfile.audioMode.value)
        binding.toggleAudioMode.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked || syncing) return@addOnButtonCheckedListener
            val mode = if (checkedId == R.id.btnModeStable) AudioQualityMode.STABLE else AudioQualityMode.HD_REALTIME
            if (mode == IntercomStateHolder.state.value.audioMode) return@addOnButtonCheckedListener
            RiderProfile.setAudioMode(mode)
            IntercomStateHolder.setAudioMode(mode)
            Toast.makeText(
                requireContext(),
                if (mode == AudioQualityMode.STABLE) R.string.audio_mode_warn_stable else R.string.audio_mode_warn_hd,
                Toast.LENGTH_LONG
            ).show()
        }

        // Bisukan mikrofon
        binding.switchMute.setOnCheckedChangeListener { _, isChecked ->
            if (!syncing) IntercomStateHolder.setMuted(isChecked)
        }

        // Slider penguat volume suara rider: 0% (normal) .. 300% (+24 dB)
        binding.sliderBoost.valueTo = BoostScale.MAX_PERCENT.toFloat()
        binding.sliderBoost.setLabelFormatter { getString(R.string.intercom_boost_label_fmt, it.toInt()) }
        binding.sliderBoost.addOnChangeListener { _, value, fromUser ->
            if (fromUser && !syncing) IntercomStateHolder.setBoostPercent(value.toInt())
            showBoostValue(value.toInt())
        }

        setupMusic()
        setupTabsAndPlaylists()

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { IntercomStateHolder.state.collect { render(it) } }
                launch { MusicStateHolder.state.collect { renderMusic(it) } }
                launch { MusicPlaylists.lists.collect { renderPlaylists() } }
                launch { MusicShare.status.collect { renderShare(it) } }
                launch { AudioRouting.state.collect { renderRouting(it) } }
                launch {
                    RiderProfile.room.collect {
                        binding.btnIntercomRoom.text = getString(R.string.radar_room_button, RiderProfile.formatRoom(it))
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------- Hotspot (LAN Only)

    /** Teks QR terakhir yang sudah digambar, agar bitmap tidak dibuat ulang tiap render. */
    private var shownQr: String? = null

    private fun setupHotspot() {
        binding.switchHotspotMode.setOnCheckedChangeListener { _, isChecked ->
            if (syncing) return@setOnCheckedChangeListener
            RiderProfile.setHotspotIntercom(isChecked)
            if (isChecked) RiderProfile.setInternetIntercom(false) // saling eksklusif dengan Internet
            IntercomStateHolder.setTransport(if (isChecked) IntercomTransport.HOTSPOT else IntercomTransport.P2P)
        }
        binding.btnHotspotHost.setOnClickListener {
            IntercomStateHolder.setHotspotRole(HotspotRole.HOST)
            turnOn()
        }
        binding.btnHotspotScan.setOnClickListener { scanHotspotQr() }
        binding.btnHotspotRefresh.setOnClickListener { IntercomService.refreshHotspotQr(requireContext()) }
    }

    private fun scanHotspotQr() {
        val ctx = requireContext()
        val options = GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .enableAutoZoom()
            .build()
        GmsBarcodeScanning.getClient(ctx, options).startScan()
            .addOnSuccessListener { b -> onHotspotCode(b.rawValue.orEmpty()) }
            .addOnCanceledListener { /* pengguna menutup pemindai */ }
            .addOnFailureListener {
                // Modul pemindai Google belum ada/tidak tersedia: beri jalur manual (tempel kode)
                if (_binding != null) {
                    Toast.makeText(ctx, R.string.hotspot_scan_unavailable, Toast.LENGTH_LONG).show()
                    askPasteHotspotCode()
                }
            }
    }

    private fun askPasteHotspotCode() {
        val input = EditText(requireContext()).apply {
            hint = getString(R.string.hotspot_paste_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            maxLines = 3
        }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val holder = FrameLayout(requireContext()).apply { setPadding(pad, pad / 2, pad, 0); addView(input) }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.hotspot_paste_title)
            .setView(holder)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.hotspot_paste_confirm) { _, _ -> onHotspotCode(input.text?.toString().orEmpty()) }
            .show()
    }

    /** Kode QR/tempel diterima: simpan untuk Service lalu nyalakan Interkom sebagai klien. */
    private fun onHotspotCode(raw: String) {
        val pairing: HsPairing? = HsPairing.parse(raw)
        if (pairing == null) {
            Snackbar.make(binding.root, R.string.hotspot_scan_invalid, Snackbar.LENGTH_LONG).show()
            return
        }
        HotspotSession.pendingPairing = pairing
        IntercomStateHolder.setHotspotRole(HotspotRole.CLIENT)
        turnOn()
    }

    private fun renderHotspot(s: IntercomState) {
        val b = _binding ?: return
        val hotspot = s.transport == IntercomTransport.HOTSPOT
        syncing = true
        b.switchHotspotMode.isChecked = hotspot
        b.switchHotspotMode.isEnabled = s.status == IntercomStatus.OFF
        syncing = false
        b.layoutHotspot.isVisible = hotspot
        if (!hotspot) return
        b.layoutHotspotButtons.isVisible = s.status == IntercomStatus.OFF

        val isHost = s.hotspotRole == HotspotRole.HOST
        val on = s.status != IntercomStatus.OFF
        val text = when (s.hotspotPhase) {
            HotspotPhase.IDLE -> if (on) getString(R.string.hotspot_status_connecting) else null
            HotspotPhase.STARTING_AP -> getString(R.string.hotspot_status_starting_ap)
            HotspotPhase.WAITING_CLIENTS -> getString(R.string.hotspot_status_waiting)
            HotspotPhase.JOINING_WIFI -> getString(R.string.hotspot_status_joining_wifi)
            HotspotPhase.CONNECTING -> getString(R.string.hotspot_status_connecting)
            HotspotPhase.CONNECTED ->
                if (isHost) getString(R.string.hotspot_status_connected_host, s.peers.size)
                else getString(R.string.hotspot_status_connected_client)
            HotspotPhase.RECONNECTING -> getString(R.string.hotspot_status_reconnecting)
            HotspotPhase.FAILED -> getString(R.string.hotspot_status_failed, s.hotspotDetail.orEmpty())
        }
        b.tvHotspotStatus.text = text
        b.tvHotspotStatus.isVisible = on && text != null

        val qr = s.hotspotQr
        val showQr = on && isHost && qr != null
        b.layoutHotspotQr.isVisible = showQr
        if (showQr && qr != shownQr) {
            shownQr = qr
            b.ivHotspotQr.setImageBitmap(QrBitmap.create(qr!!))
        }
        if (!showQr) shownQr = null
        if (showQr) {
            b.tvHotspotInfo.text = getString(
                R.string.hotspot_info_fmt, s.hotspotSsid.orEmpty(), RiderProfile.formatRoom(s.hotspotRoom.orEmpty())
            )
        }
    }

    // ---------------------------------------------------------------- Pengumuman, kualitas koneksi

    private fun setupAwareness() {
        val ctx = requireContext()
        AwarenessPrefs.init(ctx)
        binding.switchAnnounceJoin.isChecked = AwarenessPrefs.joinLeave.value
        binding.switchAnnounceBattery.isChecked = AwarenessPrefs.battery.value
        binding.switchAnnounceDistance.isChecked = AwarenessPrefs.distance.value
        binding.sliderAnnounceDistance.value = AwarenessPrefs.distanceM.value.toFloat()
        binding.tvAnnounceDistance.text = getString(R.string.announce_distance_fmt, AwarenessPrefs.distanceM.value)
        binding.sliderAnnounceDistance.isEnabled = AwarenessPrefs.distance.value
        binding.switchAnnounceJoin.setOnCheckedChangeListener { _, on -> AwarenessPrefs.setJoinLeave(on) }
        binding.switchAnnounceBattery.setOnCheckedChangeListener { _, on -> AwarenessPrefs.setBattery(on) }
        binding.switchAnnounceDistance.setOnCheckedChangeListener { _, on ->
            AwarenessPrefs.setDistance(on)
            binding.sliderAnnounceDistance.isEnabled = on
        }
        binding.sliderAnnounceDistance.addOnChangeListener { _, v, fromUser ->
            if (fromUser) {
                AwarenessPrefs.setDistanceM(v.toInt())
                binding.tvAnnounceDistance.text = getString(R.string.announce_distance_fmt, v.toInt())
            }
        }
        binding.btnAnnounceTest.setOnClickListener {
            Announcer.init(ctx)
            if (Announcer.ready) Announcer.speak(getString(R.string.announce_test_text))
            else Toast.makeText(ctx, R.string.announce_tts_not_ready, Toast.LENGTH_LONG).show()
        }
    }

    /** Satu baris per rider: titik warna kualitas jalur, nama, RTT, baterai. Sumber ukuran bergantung transport (lihat README). */
    private fun peerListText(s: IntercomState): CharSequence {
        val sb = SpannableStringBuilder()
        s.peers.forEachIndexed { i, p ->
            if (i > 0) sb.append('\n')
            val q = s.peerQuality[p.id]
            val color = when (q?.level) {
                QualityLevel.GOOD -> 0xFF2E7D32.toInt()
                QualityLevel.FAIR -> 0xFFF9A825.toInt()
                QualityLevel.POOR -> 0xFFC62828.toInt()
                else -> Color.GRAY
            }
            val start = sb.length
            sb.append("\u25CF ")
            sb.setSpan(ForegroundColorSpan(color), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.append(p.name)
            val parts = ArrayList<String>(2)
            parts += when {
                q == null || q.level == QualityLevel.UNKNOWN -> getString(R.string.peer_quality_unknown)
                q.rttMs == null -> getString(R.string.peer_quality_poor_silent)
                else -> getString(R.string.peer_rtt_fmt, q.rttMs)
            }
            s.peerBattery[p.id]?.let {
                parts += getString(if (it.charging) R.string.peer_battery_charging_fmt else R.string.peer_battery_fmt, it.levelPct)
            }
            sb.append("  \u00B7  ").append(parts.joinToString("  \u00B7  "))
        }
        return sb
    }

    // ---------------------------------------------------------------- Input / Output Device

    private fun renderRouting(st: RoutingState) {
        val b = _binding ?: return
        fillRoutes(b.llRouteInput, st.inputs, input = true)
        fillRoutes(b.llRouteOutput, st.outputs, input = false)

        val inFailed = st.inputs.firstOrNull { it.kind == st.inputFallbackFrom }?.unavailable == Unavailable.FAILED
        val inLines = listOfNotNull(
            st.inputFallbackFrom?.let {
                getString(if (inFailed) R.string.route_fallback_failed_fmt else R.string.route_fallback_fmt, routeTitle(it, true))
            },
            getString(R.string.route_sco_connecting).takeIf { st.scoPhase == ScoPhase.CONNECTING },
            getString(R.string.route_bt_mic_note).takeIf { st.scoActive && st.inputFallbackFrom == null },
            getString(R.string.route_input_mismatch).takeIf { st.inputMismatch },
            st.routedInput?.let { getString(R.string.route_actual_fmt, it) }
        )
        b.tvRouteInputNote.text = inLines.joinToString("\n")
        b.tvRouteInputNote.isVisible = inLines.isNotEmpty()

        val outLines = listOfNotNull(
            st.outputFallbackFrom?.let { getString(R.string.route_fallback_fmt, routeTitle(it, false)) },
            getString(R.string.route_output_unsupported).takeIf { st.outputRoutingUnsupported },
            getString(R.string.route_output_mismatch).takeIf { st.outputMismatch },
            st.routedOutput?.let { getString(R.string.route_actual_fmt, it) }
        )
        b.tvRouteOutputNote.text = outLines.joinToString("\n")
        b.tvRouteOutputNote.isVisible = outLines.isNotEmpty()
    }

    private fun routeTitle(k: RouteKind, input: Boolean): String = getString(
        when (k) {
            RouteKind.PHONE -> if (input) R.string.route_in_phone else R.string.route_out_phone
            RouteKind.WIRED -> if (input) R.string.route_in_wired else R.string.route_out_wired
            RouteKind.BLUETOOTH -> if (input) R.string.route_in_bt else R.string.route_out_bt
        }
    )

    private fun fillRoutes(container: ViewGroup, options: List<RouteOption>, input: Boolean) {
        container.removeAllViews()
        val inflater = LayoutInflater.from(container.context)
        for (o in options) {
            val row = inflater.inflate(R.layout.item_audio_route, container, false)
            row.findViewById<android.widget.ImageView>(R.id.ivRouteIcon).setImageResource(
                when (o.kind) {
                    RouteKind.PHONE -> R.drawable.ic_route_phone
                    RouteKind.WIRED -> R.drawable.ic_route_wired
                    RouteKind.BLUETOOTH -> R.drawable.ic_route_bluetooth
                }
            )
            row.findViewById<android.widget.TextView>(R.id.tvRouteTitle).text = routeTitle(o.kind, input)
            val status = when {
                o.unavailable == Unavailable.NO_PERMISSION -> getString(R.string.route_status_no_permission)
                o.unavailable == Unavailable.FAILED -> getString(R.string.route_status_failed)
                !o.available -> getString(R.string.route_status_unavailable)
                else -> {
                    val dev = o.deviceName ?: if (o.kind == RouteKind.PHONE) getString(R.string.route_status_builtin) else null
                    listOfNotNull(
                        dev, getString(R.string.route_status_connected).takeIf { o.kind != RouteKind.PHONE },
                        getString(R.string.route_status_active).takeIf { o.selected }
                    ).joinToString(" \u00B7 ")
                }
            }
            row.findViewById<android.widget.TextView>(R.id.tvRouteStatus).text = status
            row.findViewById<android.widget.RadioButton>(R.id.rbRoute).isChecked = o.selected
            row.isEnabled = o.available
            row.alpha = if (o.available) 1f else 0.45f
            if (o.available) {
                row.setOnClickListener {
                    if (input) AudioRouting.chooseInput(o.kind) else AudioRouting.chooseOutput(o.kind)
                }
            }
            container.addView(row)
        }
    }

    private fun showBoostValue(percent: Int) {
        binding.tvBoostValue.text = if (percent == 0) {
            getString(R.string.intercom_boost_normal)
        } else {
            getString(R.string.intercom_boost_value, percent, BoostScale.toDb(percent))
        }
        binding.tvBoostWarn.visibility =
            if (percent > BoostScale.WARN_ABOVE_PERCENT) View.VISIBLE else View.GONE
    }

    // ---------------------------------------------------------------- tab Interkom / Musik + playlist

    private fun setupTabsAndPlaylists() {
        MusicPlaylists.init(requireContext())
        MusicShare.init(requireContext())
        binding.switchShare.isChecked = MusicShare.isEnabled()
        binding.switchShare.setOnCheckedChangeListener { _, on ->
            if (!syncing) MusicShare.setEnabled(requireContext(), on)
        }
        val tabs = binding.tabsMode
        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) = showPanel(tab.position)
            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) = Unit
        })
        tabs.getTabAt(currentPanel)?.select()
        showPanel(currentPanel)

        binding.rvPlaylistTracks.layoutManager = LinearLayoutManager(requireContext())
        binding.rvPlaylistTracks.adapter = trackAdapter
        binding.btnPlaylistNew.setOnClickListener { askNewPlaylist() }
        binding.btnPlaylistAdd.setOnClickListener {
            if (selectedPlaylistId != null) playlistPicker.launch(arrayOf("audio/*"))
        }
        binding.btnPlaylistPlay.setOnClickListener { playPlaylistFrom(0) }
    }

    private fun renderShare(s: MusicShare.Status) {
        val b = _binding ?: return
        syncing = true
        b.switchShare.isChecked = s.enabled
        syncing = false
        val lines = ArrayList<String>()
        when {
            !s.enabled -> Unit
            !s.linked -> lines += getString(R.string.share_need_intercom)
            s.peerCount == 0 -> lines += getString(R.string.share_alone)
            else -> lines += getString(R.string.share_connected_fmt, s.peerCount)
        }
        if (s.enabled && s.linked) {
            s.title?.let { t ->
                lines += getString(R.string.share_track_fmt, t)
                lines += if (s.isOwner || s.ownerName == null) getString(R.string.share_owner_me)
                else getString(R.string.share_owner_fmt, s.ownerName)
            }
            s.sending.forEach { (name, pct) -> lines += getString(R.string.share_sending_fmt, name, pct) }
            s.receivingPercent?.let { lines += getString(R.string.share_receiving_fmt, it) }
            when (s.note) {
                "unreadable" -> lines += getString(R.string.share_note_unreadable)
                "too_big" -> lines += getString(R.string.share_note_too_big)
                "corrupt" -> lines += getString(R.string.share_note_corrupt)
            }
        }
        b.tvShareStatus.text = lines.joinToString("\n")
        b.tvShareStatus.isVisible = lines.isNotEmpty()
    }

    private fun showPanel(position: Int) {
        currentPanel = position
        binding.panelIntercom.isVisible = position == 0
        binding.panelMusic.isVisible = position == 1
    }

    private fun renderPlaylists() {
        val b = _binding ?: return
        val lists = MusicPlaylists.lists.value
        if (lists.none { it.id == selectedPlaylistId }) selectedPlaylistId = lists.firstOrNull()?.id

        b.chipPlaylists.removeAllViews()
        lists.forEach { p ->
            val chip = layoutInflater.inflate(R.layout.item_playlist_chip, b.chipPlaylists, false) as Chip
            chip.text = p.name
            chip.isChecked = p.id == selectedPlaylistId
            chip.setOnClickListener {
                selectedPlaylistId = p.id
                renderPlaylists()
            }
            chip.setOnLongClickListener {
                askDeletePlaylist(p)
                true
            }
            b.chipPlaylists.addView(chip)
        }

        val current = MusicPlaylists.get(selectedPlaylistId)
        val tracks = current?.tracks.orEmpty()
        b.tvPlaylistInfo.text = if (current == null) {
            getString(R.string.playlist_hint_long_press)
        } else {
            getString(R.string.playlist_count_fmt, tracks.size, current.name) + "\n" +
                getString(R.string.playlist_hint_long_press)
        }
        b.tvPlaylistEmpty.isVisible = current != null && tracks.isEmpty()
        b.btnPlaylistPlay.isEnabled = tracks.isNotEmpty()
        b.btnPlaylistAdd.isEnabled = current != null
        trackAdapter.submit(tracks)
    }

    /** Jadikan isi playlist sebagai antrean pemutar (bila belum sama), lalu putar lagu ke-[index]. */
    private fun playPlaylistFrom(index: Int) {
        val tracks = MusicPlaylists.get(selectedPlaylistId)?.tracks.orEmpty()
        if (index !in tracks.indices) return
        val queue = MusicStateHolder.state.value.queue
        if (queue.map { it.uri } != tracks.map { it.uri }) MusicStateHolder.setQueue(tracks)
        MusicService.playIndex(requireContext(), index)
    }

    private fun askNewPlaylist() {
        val input = EditText(requireContext()).apply {
            hint = getString(R.string.playlist_name_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            maxLines = 1
        }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val holder = FrameLayout(requireContext()).apply {
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.playlist_create_title)
            .setView(holder)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.playlist_create_confirm) { _, _ ->
                val id = MusicPlaylists.create(input.text?.toString().orEmpty())
                if (id == null) {
                    Snackbar.make(binding.root, R.string.playlist_create_failed, Snackbar.LENGTH_SHORT).show()
                } else {
                    selectedPlaylistId = id
                    renderPlaylists()
                }
            }
            .show()
    }

    private fun askDeletePlaylist(p: Playlist) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(getString(R.string.playlist_delete_title, p.name))
            .setMessage(R.string.playlist_delete_msg)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.playlist_delete_confirm) { _, _ -> MusicPlaylists.delete(p.id) }
            .show()
    }

    // ---------------------------------------------------------------- pemutar musik

    private fun setupMusic() {
        val ctx = requireContext()
        binding.btnPickMusic.setOnClickListener { musicPicker.launch(arrayOf("audio/*")) }
        binding.btnLibrary.setOnClickListener { showLibrary() }
        binding.btnPlaybackMode.setOnClickListener { MusicStateHolder.togglePlaybackMode() }
        binding.btnPlayPause.setOnClickListener {
            val m = MusicStateHolder.state.value
            when {
                m.queue.isEmpty() -> musicPicker.launch(arrayOf("audio/*"))
                m.active -> MusicService.toggle(ctx)
                else -> MusicService.playIndex(ctx, m.index.coerceAtLeast(0))
            }
        }
        binding.btnNext.setOnClickListener { if (MusicStateHolder.state.value.active) MusicService.next(ctx) }
        binding.btnPrev.setOnClickListener { if (MusicStateHolder.state.value.active) MusicService.previous(ctx) }
        binding.switchDucking.setOnCheckedChangeListener { _, checked ->
            if (!syncing) MusicStateHolder.setDucking(checked)
        }
        binding.sliderMusic.setLabelFormatter { formatTime(it.toInt()) }
        binding.sliderMusic.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {
                seeking = true
            }

            override fun onStopTrackingTouch(slider: Slider) {
                seeking = false
                if (MusicStateHolder.state.value.active) MusicService.seekTo(requireContext(), slider.value.toInt())
            }
        })
    }

    private fun renderMusic(m: MusicState) {
        syncing = true
        binding.tvTrackTitle.text = m.current?.title ?: getString(R.string.music_no_track)
        binding.tvTrackInfo.text = if (m.queue.isEmpty()) {
            getString(R.string.music_pick_hint)
        } else {
            var info = getString(R.string.music_position_in_queue, m.index + 1, m.queue.size)
            info += " • " + getString(
                if (m.playbackMode == PlaybackMode.REPEAT_ONE) R.string.music_mode_short_one else R.string.music_mode_short_next
            )
            if (m.ducked) info += " • " + getString(R.string.music_ducked)
            info
        }
        binding.btnPlayPause.setIconResource(if (m.playing) R.drawable.ic_pause else R.drawable.ic_play)
        binding.btnPlayPause.contentDescription =
            getString(if (m.playing) R.string.music_pause else R.string.music_play)
        binding.switchDucking.isChecked = m.duckingEnabled
        val repeatOne = m.playbackMode == PlaybackMode.REPEAT_ONE
        binding.btnPlaybackMode.setIconResource(if (repeatOne) R.drawable.ic_repeat_one else R.drawable.ic_repeat)
        binding.btnPlaybackMode.contentDescription =
            getString(if (repeatOne) R.string.music_mode_repeat_one else R.string.music_mode_auto_next)

        if (!seeking) {
            setSeek(m.positionMs, m.durationMs)
            binding.tvMusicTime.text = "${formatTime(m.positionMs)} / ${formatTime(m.durationMs)}"
        }
        syncing = false

        m.error?.let {
            Snackbar.make(binding.root, it, Snackbar.LENGTH_LONG).show()
            MusicStateHolder.clearError()
        }
    }

    /** Perpustakaan: daftar lagu yang dimuat; ketuk untuk memutar, tombol untuk menambah/mengosongkan. */
    private fun showLibrary() {
        val m = MusicStateHolder.state.value
        if (m.queue.isEmpty()) {
            musicPicker.launch(arrayOf("audio/*"))
            return
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(getString(R.string.music_library_title, m.queue.size))
            .setSingleChoiceItems(m.queue.map { it.title }.toTypedArray(), m.index) { d, i ->
                MusicService.playIndex(requireContext(), i)
                d.dismiss()
            }
            .setPositiveButton(R.string.music_pick) { _, _ -> musicPicker.launch(arrayOf("audio/*")) }
            .setNeutralButton(R.string.music_library_clear) { _, _ ->
                if (MusicStateHolder.state.value.active) MusicService.stop(requireContext())
                MusicStateHolder.clearQueue()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Urutan set valueTo/value dijaga agar nilai tidak pernah di luar rentang (Slider akan crash). */
    private fun setSeek(positionMs: Int, durationMs: Int) {
        val slider = binding.sliderMusic
        val to = maxOf(1f, durationMs.toFloat())
        val value = positionMs.toFloat().coerceIn(0f, to)
        if (to < slider.value) {
            slider.value = value
            slider.valueTo = to
        } else {
            slider.valueTo = to
            slider.value = value
        }
        slider.isEnabled = durationMs > 0
    }

    private fun formatTime(ms: Int): String {
        val total = ms / 1000
        return String.format(java.util.Locale.US, "%d:%02d", total / 60, total % 60)
    }

    private fun displayName(uri: Uri): String {
        val cursor = requireContext().contentResolver.query(
            uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null
        )
        val name = cursor?.use { if (it.moveToFirst()) it.getString(0) else null }
        return (name ?: uri.lastPathSegment ?: getString(R.string.music_no_track)).substringBeforeLast('.')
    }

    private fun turnOn() {
        val missing = PermissionHelper.missingPermissions(requireContext())
        if (PermissionHelper.intercomMissing(requireContext()).isEmpty()) {
            IntercomService.start(requireContext())
            BackgroundSetupDialog.showIfNeeded(requireContext(), parentFragmentManager)
        } else {
            permissionLauncher.launch(missing)
        }
    }

    private fun render(s: IntercomState) {
        syncing = true
        val busy = s.status == IntercomStatus.STARTING || s.status == IntercomStatus.STOPPING
        val on = s.status == IntercomStatus.STARTING || s.status == IntercomStatus.ACTIVE
        binding.switchIntercom.isChecked = on
        binding.switchIntercom.isEnabled = !busy
        binding.switchMute.isChecked = s.muted
        val internet = s.transport == IntercomTransport.INTERNET
        binding.switchInternetMode.isChecked = internet
        binding.switchInternetMode.isEnabled = s.status == IntercomStatus.OFF
        if (binding.sliderBoost.value != s.boostPercent.toFloat()) {
            binding.sliderBoost.value = s.boostPercent.toFloat()
        }
        showBoostValue(s.boostPercent)
        syncing = false

        // Mode koneksi
        binding.tvTransportHint.setText(
            if (internet) R.string.intercom_mode_hint_internet else R.string.intercom_mode_hint_p2p
        )
        if (s.transport == IntercomTransport.HOTSPOT) binding.tvTransportHint.setText(R.string.hotspot_top_hint)
        renderHotspot(s)
        binding.btnIntercomRoom.isVisible = internet
        binding.tvRelayStatus.isVisible = internet
        val active = s.status == IntercomStatus.ACTIVE
        binding.tvRelayStatus.text = when {
            !RadarConfig.FIREBASE_DB_URL.trim().startsWith("https://") -> getString(R.string.intercom_firebase_missing)
            !active -> getString(R.string.intercom_net_idle)
            s.netStatus == NetStatus.FAILED -> getString(R.string.intercom_net_failed)
            s.netStatus == NetStatus.CONNECTED ->
                if (s.peers.isEmpty()) getString(R.string.intercom_net_waiting) else getString(R.string.intercom_net_connected)
            else -> getString(R.string.intercom_net_connecting)
        }
        binding.btnNetRetry.isVisible = internet && active && s.netStatus == NetStatus.FAILED

        // Mode kualitas audio hanya relevan untuk WebRTC (mode Internet)
        binding.layoutAudioMode.isVisible = internet
        syncing = true
        binding.toggleAudioMode.check(
            if (s.audioMode == AudioQualityMode.STABLE) R.id.btnModeStable else R.id.btnModeHd
        )
        binding.tvAudioModeHint.setText(
            if (s.audioMode == AudioQualityMode.STABLE) R.string.audio_mode_hint_stable else R.string.audio_mode_hint_hd
        )
        syncing = false

        // Status
        var status = when (s.status) {
            IntercomStatus.OFF -> getString(R.string.intercom_status_off)
            IntercomStatus.STARTING -> getString(R.string.intercom_status_starting)
            IntercomStatus.STOPPING -> getString(R.string.intercom_status_stopping)
            IntercomStatus.ACTIVE ->
                if (internet && s.netStatus == NetStatus.FAILED) getString(R.string.intercom_net_failed_short)
                else if (internet && s.netStatus != NetStatus.CONNECTED) getString(R.string.intercom_net_connecting)
                else if (s.peers.isEmpty()) getString(R.string.intercom_status_on)
                else getString(R.string.intercom_status_connected, s.peers.size)
        }
        if (s.status == IntercomStatus.ACTIVE && s.transmitting) {
            status += " • " + getString(R.string.intercom_status_talking)
        }
        binding.tvIntercomStatus.text = status

        // Rider terhubung
        binding.tvPeerCount.text = if (s.peers.isEmpty()) {
            getString(R.string.intercom_peers_zero)
        } else {
            getString(R.string.intercom_peers_count, s.peers.size)
        }
        binding.tvPeerNames.visibility = if (s.peers.isEmpty()) View.GONE else View.VISIBLE
        binding.tvPeerNames.text = peerListText(s)

        // Filter suara
        binding.tvEffects.text = if (s.status != IntercomStatus.ACTIVE) {
            getString(R.string.intercom_effects_inactive)
        } else {
            val na = getString(R.string.intercom_effect_unsupported)
            fun line(label: Int, ok: Boolean) =
                getString(label) + ": " + (if (ok) "✓" else na)
            listOf(
                line(R.string.intercom_effect_echo, s.effects.echoCanceler),
                line(R.string.intercom_effect_noise, s.effects.noiseSuppressor),
                line(R.string.intercom_effect_loudness, s.effects.loudnessEnhancer)
            ).joinToString("\n")
        }

        // Galat sekali tampil
        s.error?.let {
            Snackbar.make(binding.root, it, Snackbar.LENGTH_LONG).show()
            IntercomStateHolder.clearError()
        }
    }

    private fun setSwitchChecked(checked: Boolean) {
        syncing = true
        binding.switchIntercom.isChecked = checked
        syncing = false
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
