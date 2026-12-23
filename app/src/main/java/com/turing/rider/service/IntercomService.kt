package com.turing.rider.service

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.turing.rider.MainActivity
import com.turing.rider.R
import com.turing.rider.audio.AudioEngine
import com.turing.rider.audio.EffectStatus
import com.turing.rider.awareness.AwarenessCoordinator
import com.turing.rider.awareness.BatteryInfo
import com.turing.rider.awareness.FriendPos
import com.turing.rider.awareness.PeerQuality
import com.turing.rider.hotspot.HotspotIntercom
import com.turing.rider.location.LocationHub
import com.turing.rider.hotspot.HotspotPhase
import com.turing.rider.hotspot.HotspotRole
import com.turing.rider.hotspot.HotspotSession
import com.turing.rider.hotspot.HsPairing
import com.turing.rider.hotspot.HsPeer
import com.turing.rider.music.MusicShare
import com.turing.rider.p2p.NearbyIntercom
import com.turing.rider.p2p.Peer
import com.turing.rider.radar.RadarConfig
import com.turing.rider.radar.RadarFix
import com.turing.rider.radar.RadarHub
import com.turing.rider.radar.RiderProfile
import com.turing.rider.social.AppVisibility
import com.turing.rider.social.ChatNotifier
import com.turing.rider.social.ChatRepository
import com.turing.rider.social.FriendRepository
import com.turing.rider.voice.NetStatus
import com.turing.rider.voice.WebRtcIntercomManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

/**
 * Foreground service interkom: menjaga AudioEngine + Nearby (P2P) atau WebRTC (Internet) tetap hidup
 * saat layar terkunci atau aplikasi di latar belakang.
 *
 * Kontrol dari luar lewat companion ([start], [stop]); mute/boost lewat [IntercomStateHolder].
 */
class IntercomService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Satu thread untuk operasi audio yang memblokir (start/stop), berurutan dan tidak di UI thread. */
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "MyTuring-IntercomWorker") }
    private val workerDispatcher = worker.asCoroutineDispatcher()

    private lateinit var engine: AudioEngine
    private lateinit var nearby: NearbyIntercom
    private lateinit var hotspot: HotspotIntercom
    private lateinit var awareness: AwarenessCoordinator
    @Volatile private var webrtc: WebRtcIntercomManager? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private var foregroundStarted = false
    private var stopping = false

    /** Jalur "Dengar bareng" lewat Nearby (mode P2P offline). */
    private val nearbyLink = object : MusicShare.MusicLink {
        override fun peerIds(): List<String> = nearby.peerIds()
        override fun nameOf(peerId: String): String =
            IntercomStateHolder.state.value.peers.firstOrNull { it.id == peerId }?.name ?: "Rider"
        override fun send(peerId: String, packet: ByteArray): Boolean = nearby.sendMusic(peerId, packet)
        override fun backlogBytes(peerId: String): Long = nearby.musicBacklog(peerId)
    }

    /** Jalur "Dengar bareng" lewat saluran data WebRTC (mode Internet). Mengikuti manager yang sedang aktif. */
    private val webrtcLink = object : MusicShare.MusicLink {
        override fun peerIds(): List<String> = webrtc?.musicPeerIds() ?: emptyList()
        override fun nameOf(peerId: String): String = webrtc?.musicNameOf(peerId) ?: "Rider"
        override fun send(peerId: String, packet: ByteArray): Boolean = webrtc?.sendMusic(peerId, packet) ?: false
        override fun backlogBytes(peerId: String): Long = webrtc?.musicBacklog(peerId) ?: 0L
    }

    /** Jalur "Dengar bareng" lewat server relay Hotspot (mode Hotspot LAN Only). id = riderId. */
    private val hotspotLink = object : MusicShare.MusicLink {
        override fun peerIds(): List<String> = hotspot.peerIds()
        override fun nameOf(peerId: String): String =
            IntercomStateHolder.state.value.peers.firstOrNull { it.id == peerId }?.name ?: "Rider"
        override fun send(peerId: String, packet: ByteArray): Boolean = hotspot.sendMusic(peerId, packet)
        override fun backlogBytes(peerId: String): Long = hotspot.musicBacklog(peerId)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        ChatNotifier.ensureChannel(this)
        MusicShare.init(this)

        engine = AudioEngine(this, object : AudioEngine.Listener {
            override fun onCapturedFrame(pcm: ByteArray) {
                // Mode P2P (Nearby) dan Hotspot memakai AudioEngine ini. Mode Internet: mikrofon dikelola WebRTC sendiri.
                if (IntercomStateHolder.state.value.transport == IntercomTransport.HOTSPOT) hotspot.broadcast(pcm)
                else nearby.broadcast(pcm)
            }

            override fun onError(message: String) {
                IntercomStateHolder.setError(message)
                scope.launch { shutdown() }
            }
        })

        nearby = NearbyIntercom(this, object : NearbyIntercom.Callback {
            private var known = emptyMap<String, Peer>()

            override fun onPeersChanged(peers: List<Peer>) {
                val now = peers.associateBy { it.id }
                (known.keys - now.keys).forEach { id ->
                    engine.removePeer(id)
                    RadarHub.removePeer(id)
                    known[id]?.riderId?.takeIf { it.isNotBlank() }
                        ?.let { FriendRepository.touchSeen(it, System.currentTimeMillis()) }
                }
                peers.forEach { if (it.riderId.isNotBlank()) FriendRepository.onPaired(it.riderId, it.name) }
                known = now
                IntercomStateHolder.update { copy(peers = peers) }
                MusicShare.onPeersChanged()
                awareness.onPeers(peers.associate { it.id to it.name })
            }

            override fun onPeerRtt(peerId: String, rttMs: Long) = awareness.onRtt(peerId, rttMs)

            override fun onPeerStatus(peerId: String, batteryPct: Int, charging: Boolean) =
                awareness.onStatus(peerId, batteryPct, charging)

            override fun onMusicPacket(peerId: String, packet: ByteArray) = MusicShare.onPacket(peerId, packet)

            override fun onChatReceived(peerId: String, json: ByteArray) = ChatRepository.onNearbyPacket(json)

            override fun onAudioReceived(peerId: String, pcm: ByteArray) = engine.playFrame(peerId, pcm)

            override fun onLocationReceived(peerId: String, fix: RadarFix) {
                val name = IntercomStateHolder.state.value.peers
                    .firstOrNull { it.id == peerId }?.name ?: getString(R.string.radar_friend_default_name)
                RadarHub.onRemoteFix(peerId, name, fix)
            }

            override fun onError(message: String) = IntercomStateHolder.setError(message)
        })

        hotspot = HotspotIntercom(this, hotspotCallback(), hotspotEvents())
        awareness = AwarenessCoordinator(this, awarenessHost())

        observeState()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> begin()
            ACTION_STOP -> shutdown()
            ACTION_TOGGLE_MUTE -> IntercomStateHolder.setMuted(!IntercomStateHolder.state.value.muted)
            ACTION_RETRY_NET -> retryInternetVoice()
            ACTION_HOTSPOT_REFRESH_QR -> if (!stopping) hotspot.refreshQr()
            else -> if (!foregroundStarted) stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        // Jaring pengaman jika sistem menghancurkan service tanpa lewat shutdown().
        RadarHub.setSender(null)
        ChatRepository.nearbySend = null
        awareness.stop()
        MusicShare.detach()
        if (!stopping) {
            webrtc?.stop()
            webrtc = null
            nearby.stop()
            hotspot.stop()
            engine.stop()
            releaseWakeLock()
            IntercomStateHolder.reset()
        }
        scope.cancel()
        worker.shutdown()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- siklus hidup

    private fun begin() {
        // startForegroundService() mewajibkan startForeground() segera, jadi selalu dipanggil dulu.
        if (!enterForeground()) {
            IntercomStateHolder.setError(getString(R.string.intercom_error_foreground))
            IntercomStateHolder.reset()
            stopSelf()
            return
        }
        if (stopping || IntercomStateHolder.state.value.status != IntercomStatus.OFF) return

        acquireWakeLock()
        IntercomStateHolder.update { copy(status = IntercomStatus.STARTING, error = null) }
        // Mode Hotspot = LAN Only: tidak menyalakan sinkronisasi Firebase demi interkom ini
        if (IntercomStateHolder.state.value.transport != IntercomTransport.HOTSPOT) ChatRepository.startSync()

        scope.launch {
            val internet = IntercomStateHolder.state.value.transport == IntercomTransport.INTERNET
            // Mode Internet: WebRTC memegang mikrofon/speaker sendiri, jadi AudioEngine tidak dijalankan.
            val ok = if (internet) true else withContext(workerDispatcher) { engine.start() }
            if (stopping) return@launch
            if (!ok) {
                shutdown()
                return@launch
            }
            when (IntercomStateHolder.state.value.transport) {
                IntercomTransport.P2P -> {
                    nearby.start()
                    MusicShare.attach(nearbyLink)
                    // Radar Rombongan (Mode Offline) memakai koneksi P2P yang sama untuk berbagi posisi
                    RadarHub.setSender { fix -> nearby.broadcastLocation(fix) }
                    ChatRepository.nearbySend = { rid, bytes -> nearby.sendChat(rid, bytes) }
                }
                IntercomTransport.INTERNET -> {
                    if (!startInternetVoice()) {
                        shutdown()
                        return@launch
                    }
                    MusicShare.attach(webrtcLink)
                }
                IntercomTransport.HOTSPOT -> {
                    if (!startHotspot()) {
                        shutdown()
                        return@launch
                    }
                    MusicShare.attach(hotspotLink)
                    RadarHub.setSender { fix -> hotspot.broadcastLocation(fix) }
                    ChatRepository.nearbySend = { rid, bytes -> hotspot.sendChat(rid, bytes) }
                }
            }
            IntercomStateHolder.update { copy(status = IntercomStatus.ACTIVE) }
            awareness.start() // pengumuman suara, peringatan jarak, kualitas koneksi + baterai rider
        }
    }

    private fun shutdown() {
        if (stopping) return
        stopping = true
        IntercomStateHolder.update { copy(status = IntercomStatus.STOPPING) }
        RadarHub.setSender(null)
        ChatRepository.nearbySend = null
        awareness.stop()
        MusicShare.detach() // hentikan sesi bareng, hapus file sementara
        webrtc?.stop()
        webrtc = null
        nearby.stop() // putuskan semua koneksi P2P & hentikan radio
        hotspot.stop() // tutup server/klien Hotspot, matikan hotspot lokal, lepas Wi-Fi klien

        scope.launch {
            withContext(workerDispatcher) { engine.stop() }
            releaseWakeLock()
            IntercomStateHolder.reset()
            ServiceCompat.stopForeground(this@IntercomService, ServiceCompat.STOP_FOREGROUND_REMOVE)
            foregroundStarted = false
            stopSelf()
        }
    }

    /**
     * Mulai Interkom Internet: audio WebRTC peer-to-peer, signaling lewat Firebase Realtime Database.
     * @return false (dengan pesan galat) jika URL Firebase belum diatur.
     */
    private fun startInternetVoice(): Boolean {
        if (!RadarConfig.FIREBASE_DB_URL.trim().startsWith("https://")) {
            IntercomStateHolder.setError(getString(R.string.intercom_firebase_missing))
            return false
        }
        RiderProfile.init(this)
        IntercomStateHolder.update { copy(signalingConnected = false, netStatus = NetStatus.CONNECTING) }

        val manager = WebRtcIntercomManager(
            context = this,
            room = RiderProfile.room.value,
            selfId = RiderProfile.riderId,
            selfName = RiderProfile.name.value,
            listener = object : WebRtcIntercomManager.Listener {
                // Dipanggil dari thread WebRTC; IntercomStateHolder aman lintas thread
                override fun onSignalingChanged(connected: Boolean) {
                    IntercomStateHolder.update { copy(signalingConnected = connected) }
                }

                override fun onPeersChanged(peers: List<Peer>) {
                    peers.forEach { if (it.riderId.isNotBlank()) FriendRepository.onPaired(it.riderId, it.name) }
                    IntercomStateHolder.update { copy(peers = peers) }
                    MusicShare.onPeersChanged()
                    awareness.onPeers(peers.associate { it.id to it.name })
                }

                override fun onPeerQuality(qualities: Map<String, PeerQuality>) = awareness.onQualities(qualities)

                override fun onPeerStatus(peerId: String, batteryPct: Int, charging: Boolean) =
                    awareness.onStatus(peerId, batteryPct, charging)

                override fun onStatusChannelOpen() = awareness.resendStatus()

                override fun onMusicPacket(peerId: String, data: ByteArray) = MusicShare.onPacket(peerId, data)

                override fun onMusicChannelChanged() = MusicShare.onPeersChanged()

                override fun onNetStatus(status: NetStatus) {
                    IntercomStateHolder.update { copy(netStatus = status) }
                }

                override fun onActivity(transmitting: Boolean, incoming: Boolean) {
                    IntercomStateHolder.update { copy(transmitting = transmitting, incomingVoice = incoming) }
                }

                override fun onError(message: String) {
                    IntercomStateHolder.setError(message)
                    scope.launch { shutdown() }
                }
            }
        )
        manager.setMuted(IntercomStateHolder.state.value.muted)
        manager.setBoostPercent(IntercomStateHolder.state.value.boostPercent)
        manager.setAudioMode(IntercomStateHolder.state.value.audioMode)
        webrtc = manager
        // AEC/NS software WebRTC + penguat digital aktif selama mode Internet
        IntercomStateHolder.update {
            copy(effects = EffectStatus(echoCanceler = true, noiseSuppressor = true, loudnessEnhancer = true))
        }
        manager.start()
        return true
    }

    /**
     * "Coba lagi" / ganti kode ruang saat Interkom Internet aktif: tutup sesi WebRTC lama lalu buat yang baru.
     * Jeda singkat memberi waktu mikrofon dilepas sebelum sesi baru memintanya lagi.
     */
    private fun retryInternetVoice() {
        val s = IntercomStateHolder.state.value
        if (stopping || s.status != IntercomStatus.ACTIVE || s.transport != IntercomTransport.INTERNET) return
        val old = webrtc
        webrtc = null
        old?.stop()
        IntercomStateHolder.update { copy(netStatus = NetStatus.CONNECTING, signalingConnected = false, peers = emptyList()) }
        scope.launch {
            delay(700)
            if (stopping) return@launch
            if (!startInternetVoice()) shutdown()
        }
    }

    /**
     * Mulai Interkom Hotspot (LAN Only). Host: buat room + nyalakan hotspot lokal + tampilkan QR.
     * Klien: sambung ke Wi-Fi Host dari QR yang dipindai UI ([HotspotSession.pendingPairing]).
     * @return false (dengan pesan galat) bila klien dinyalakan tanpa QR.
     */
    private fun startHotspot(): Boolean {
        RiderProfile.init(this)
        val role = IntercomStateHolder.state.value.hotspotRole
        if (role == HotspotRole.CLIENT) {
            val p = HotspotSession.pendingPairing
            if (p == null) {
                IntercomStateHolder.setError(getString(R.string.hotspot_err_no_qr))
                return false
            }
            HotspotSession.pendingPairing = null
            IntercomStateHolder.update {
                copy(hotspotPhase = HotspotPhase.JOINING_WIFI, hotspotRoom = p.room, hotspotSsid = p.ssid, hotspotQr = null, hotspotDetail = null)
            }
            hotspot.startClient(p, RiderProfile.riderId, RiderProfile.name.value)
        } else {
            val room = RiderProfile.shortRoomCode()
            IntercomStateHolder.update {
                copy(hotspotPhase = HotspotPhase.STARTING_AP, hotspotRoom = room, hotspotQr = null, hotspotSsid = null, hotspotDetail = null)
            }
            hotspot.startHost(room, RiderProfile.riderId, RiderProfile.name.value)
        }
        return true
    }

    /** Jembatan AwarenessCoordinator -> transport aktif, radar, dan state UI. */
    private fun awarenessHost() = object : AwarenessCoordinator.Host {
        override fun sendOwnStatus(batteryPct: Int, charging: Boolean) {
            when (IntercomStateHolder.state.value.transport) {
                IntercomTransport.P2P -> nearby.broadcastStatus(batteryPct, charging)
                IntercomTransport.HOTSPOT -> hotspot.broadcastStatus(batteryPct, charging)
                IntercomTransport.INTERNET -> webrtc?.sendStatus(batteryPct, charging)
            }
        }

        override fun ownLocation(): Pair<Double, Double>? =
            LocationHub.state.value.radarFix?.let { it.latitude to it.longitude }

        override fun friends(): List<FriendPos> =
            (RadarHub.offlineFriends.value.values + RadarHub.internetFriends.value)
                .map { FriendPos(it.id, it.name, it.lat, it.lon, it.updatedAt) }

        override fun publishQuality(map: Map<String, PeerQuality>) {
            IntercomStateHolder.update { copy(peerQuality = map) }
        }

        override fun publishBattery(map: Map<String, BatteryInfo>) {
            IntercomStateHolder.update { copy(peerBattery = map) }
        }
    }

    private fun hotspotEvents() = object : HotspotIntercom.Events {
        override fun onPhase(phase: HotspotPhase, detail: String?) {
            IntercomStateHolder.update { copy(hotspotPhase = phase, hotspotDetail = detail) }
        }

        override fun onPairing(pairing: HsPairing?) {
            IntercomStateHolder.update {
                copy(
                    hotspotQr = pairing?.encode(),
                    hotspotSsid = pairing?.ssid ?: hotspotSsid,
                    hotspotRoom = pairing?.room ?: hotspotRoom,
                    hotspotQrExpiresAtMs = pairing?.expiresAtMs ?: 0L
                )
            }
        }
    }

    private fun hotspotCallback() = object : HotspotIntercom.Callback {
        private var known = emptyMap<String, Peer>()

        @Synchronized
        override fun onPeersChanged(peers: List<HsPeer>) {
            val list = peers.map { Peer(it.id, it.name, it.id) } // id = riderId (stabil lintas reconnect)
            val now = list.associateBy { it.id }
            (known.keys - now.keys).forEach { id ->
                engine.removePeer(id)
                RadarHub.removePeer(id)
                FriendRepository.touchSeen(id, System.currentTimeMillis())
            }
            list.forEach { if (it.riderId.isNotBlank()) FriendRepository.onPaired(it.riderId, it.name) }
            known = now
            IntercomStateHolder.update { copy(peers = list) }
            MusicShare.onPeersChanged()
            awareness.onPeers(list.associate { it.id to it.name })
        }

        override fun onPeerRtts(rtts: Map<String, Int>) = awareness.onRtts(rtts)

        override fun onPeerStatus(peerId: String, batteryPct: Int, charging: Boolean) =
            awareness.onStatus(peerId, batteryPct, charging)

        override fun onAudioReceived(peerId: String, pcm: ByteArray) = engine.playFrame(peerId, pcm)

        override fun onLocationReceived(peerId: String, fix: RadarFix) {
            val name = IntercomStateHolder.state.value.peers
                .firstOrNull { it.id == peerId }?.name ?: getString(R.string.radar_friend_default_name)
            RadarHub.onRemoteFix(peerId, name, fix)
        }

        override fun onChatReceived(peerId: String, json: ByteArray) = ChatRepository.onNearbyPacket(json)

        override fun onMusicPacket(peerId: String, packet: ByteArray) = MusicShare.onPacket(peerId, packet)

        override fun onError(message: String) {
            IntercomStateHolder.setError(message)
            scope.launch { shutdown() }
        }
    }

    private fun enterForeground(): Boolean {
        if (foregroundStarted) return true
        val micGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (!micGranted) return false
        return try {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, buildNotification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            )
            foregroundStarted = true
            true
        } catch (e: Exception) {
            false
        }
    }

    /** Terapkan mute/boost dari state ke engine, dan perbarui notifikasi saat state berubah. */
    private fun observeState() {
        val state = IntercomStateHolder.state

        // Notifikasi chat hanya saat app di latar belakang/terkunci; saat tampil, banner ditangani MainActivity
        scope.launch {
            ChatRepository.incoming.collect { m ->
                if (AppVisibility.isForeground) return@collect
                ChatNotifier.show(this@IntercomService, m.friendId, m.callsign, ChatRepository.unread(m.friendId))
            }
        }

        scope.launch {
            state.map { it.muted }.distinctUntilChanged().collect {
                engine.muted = it
                webrtc?.setMuted(it)
            }
        }
        // Mode kualitas audio berlaku seketika pada sesi WebRTC yang sedang berjalan
        scope.launch {
            state.map { it.audioMode }.distinctUntilChanged().collect { webrtc?.setAudioMode(it) }
        }
        // setBoost() menunggu kunci engine (start/stop bisa memblokir), jadi jalankan di thread worker
        scope.launch {
            state.map { it.boostPercent }.distinctUntilChanged().collect {
                webrtc?.setBoostPercent(it)
                withContext(workerDispatcher) { engine.setBoostPercent(it) }
            }
        }
        // Nilai AudioEngine hanya relevan di mode P2P; di mode Internet nilainya datang dari WebRtcIntercomManager
        fun p2p() = IntercomStateHolder.state.value.transport != IntercomTransport.INTERNET // P2P dan Hotspot memakai AudioEngine
        scope.launch { engine.incomingVoice.collect { v -> if (p2p()) IntercomStateHolder.update { copy(incomingVoice = v) } } }
        scope.launch { engine.isTransmitting.collect { t -> if (p2p()) IntercomStateHolder.update { copy(transmitting = t) } } }
        scope.launch { engine.effects.collect { e -> if (p2p()) IntercomStateHolder.update { copy(effects = e) } } }
        scope.launch {
            state.map { listOf(it.status, it.peers.size, it.muted, it.signalingConnected, it.hotspotPhase) }.distinctUntilChanged().collect {
                if (foregroundStarted && !stopping) {
                    getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification())
                }
            }
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MyTuring:Intercom").apply {
            setReferenceCounted(false)
            acquire(MAX_WAKELOCK_MS)
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
    }

    // ---------------------------------------------------------------- notifikasi

    private fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID, getString(R.string.intercom_channel_name), NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.intercom_channel_desc)
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(): android.app.Notification {
        val s = IntercomStateHolder.state.value
        val text = buildString {
            append(
                when {
                    s.status == IntercomStatus.STARTING -> getString(R.string.intercom_notif_starting)
                    s.transport == IntercomTransport.INTERNET && !s.signalingConnected ->
                        getString(R.string.intercom_notif_net_connecting)
                    s.transport == IntercomTransport.HOTSPOT && s.peers.isEmpty() ->
                        getString(
                            if (s.hotspotRole == HotspotRole.HOST) R.string.hotspot_notif_waiting else R.string.hotspot_notif_joining
                        )
                    s.peers.isEmpty() -> getString(R.string.intercom_notif_searching)
                    else -> getString(R.string.intercom_notif_connected, s.peers.size)
                }
            )
            if (s.muted) append(getString(R.string.intercom_notif_muted_suffix))
        }

        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val muteAction = actionIntent(ACTION_TOGGLE_MUTE, 1)
        val stopAction = actionIntent(ACTION_STOP, 2)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_intercom)
            .setContentTitle(getString(R.string.intercom_notif_title))
            .setContentText(text)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(
                0,
                getString(if (s.muted) R.string.intercom_notif_unmute else R.string.intercom_notif_mute),
                muteAction
            )
            .addAction(0, getString(R.string.intercom_notif_stop), stopAction)
            .build()
    }

    private fun actionIntent(action: String, requestCode: Int): PendingIntent =
        PendingIntent.getService(
            this, requestCode,
            Intent(this, IntercomService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    // ---------------------------------------------------------------- API luar

    companion object {
        private const val ACTION_START = "com.turing.rider.action.INTERCOM_START"
        private const val ACTION_STOP = "com.turing.rider.action.INTERCOM_STOP"
        private const val ACTION_TOGGLE_MUTE = "com.turing.rider.action.INTERCOM_TOGGLE_MUTE"
        private const val ACTION_RETRY_NET = "com.turing.rider.action.INTERCOM_RETRY_NET"
        private const val ACTION_HOTSPOT_REFRESH_QR = "com.turing.rider.action.INTERCOM_HOTSPOT_REFRESH_QR"

        private const val CHANNEL_ID = "turing_intercom"
        private const val NOTIFICATION_ID = 1001
        private const val MAX_WAKELOCK_MS = 12 * 60 * 60 * 1000L

        /** Panggil dari UI saat aplikasi di latar depan, setelah izin lengkap. */
        fun start(context: Context) {
            ContextCompat.startForegroundService(
                context, Intent(context, IntercomService::class.java).setAction(ACTION_START)
            )
        }

        /** Sambung ulang Interkom Internet (tombol "Coba lagi" atau setelah kode ruang diganti). */
        fun retryNet(context: Context) {
            if (IntercomStateHolder.state.value.status != IntercomStatus.ACTIVE) return
            context.startService(Intent(context, IntercomService::class.java).setAction(ACTION_RETRY_NET))
        }

        /** Host Hotspot: buat token + QR baru (QR lama tidak lagi bisa dipakai bergabung). */
        fun refreshHotspotQr(context: Context) {
            if (IntercomStateHolder.state.value.status != IntercomStatus.ACTIVE) return
            context.startService(Intent(context, IntercomService::class.java).setAction(ACTION_HOTSPOT_REFRESH_QR))
        }

        /** Hentikan interkom: tutup audio, putuskan P2P, lepas wake lock. */
        fun stop(context: Context) {
            if (IntercomStateHolder.state.value.status == IntercomStatus.OFF) return
            context.startService(Intent(context, IntercomService::class.java).setAction(ACTION_STOP))
        }
    }
}
