package com.turing.rider.voice

import android.content.Context
import android.media.AudioAttributes
import android.os.SystemClock
import android.util.Log
import com.turing.rider.audio.BoostScale
import com.turing.rider.p2p.Peer
import org.json.JSONObject
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.RtpSender
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.audio.JavaAudioDeviceModule
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** Pengaturan WebRTC Interkom Internet. Tanpa server sendiri: STUN publik Google + signaling Firebase. */
object WebRtcConfig {
    val STUN_URLS = listOf(
        "stun:stun.l.google.com:19302",
        "stun:stun1.l.google.com:19302",
        "stun:stun2.l.google.com:19302"
    )

    data class TurnServer(val url: String, val username: String, val credential: String)
    val TURN_SERVERS: List<TurnServer> = emptyList()

    const val OPUS_CEILING_BPS = 64_000

    internal const val SIGNALING_FAIL_MS = 15_000L
    internal const val MAX_LINK_FAILURES = 2
    internal const val LOSS_RAISE_PACKETS = 5L
    internal const val JITTER_STEP_S = 0.25

    internal const val HEARTBEAT_MS = 15_000L
    internal const val PRESENCE_TTL_MS = 45_000L
    internal const val MESSAGE_TTL_MS = 30_000L
    internal const val MAINTENANCE_MS = 5_000L
    internal const val STATS_MS = 250L
    internal const val CONNECT_TIMEOUT_MS = 25_000L
    internal const val DISCONNECT_GRACE_MS = 8_000L
}

class WebRtcIntercomManager(
    context: Context,
    private val room: String,
    private val selfId: String,
    private val selfName: String,
    private val listener: Listener
) : FirebaseSignaling.Listener {

    interface Listener {
        fun onSignalingChanged(connected: Boolean)
        fun onPeersChanged(peers: List<Peer>)
        fun onNetStatus(status: NetStatus)
        fun onActivity(transmitting: Boolean, incoming: Boolean)
        fun onError(message: String)
    }

    private data class PeerInfo(val id: String, val name: String, val session: String, val ts: Long)

    private class Link(
        val peerId: String,
        val name: String,
        val remoteSession: String,
        val pc: PeerConnection
    ) {
        val createdAt = SystemClock.elapsedRealtime()
        var remoteReady = false
        val pendingIce = ArrayList<IceCandidate>()
        var remoteTrack: AudioTrack? = null
        var sender: RtpSender? = null
        var receiver: RtpReceiver? = null
        var everConnected = false
        var lostPackets = 0L
        var lostAtLastCheck = 0L
        var disconnectedAt = 0L
        var closed = false
        var lastInEnergy = -1.0
        var lastOutEnergy = -1.0
        @Volatile var state = PeerConnection.PeerConnectionState.NEW
        @Volatile var inActive = false
        @Volatile var outActive = false
    }

    private val appContext = context.applicationContext
    private val signaling = FirebaseSignaling(room, selfId, this)
    private val session = ByteArray(4).also { SecureRandom().nextBytes(it) }
        .joinToString("") { "%02x".format(it) }

    private val exec = Executors.newSingleThreadScheduledExecutor { Thread(it, "MyTuring-WebRtc") }

    private var started = false
    private var stopped = false
    private var factory: PeerConnectionFactory? = null
    private var adm: JavaAudioDeviceModule? = null
    private var audioSource: AudioSource? = null
    private var localTrack: AudioTrack? = null
    private var clockReady = false
    private var clockOffset = 0L
    private val presence = HashMap<String, PeerInfo>()
    private val links = HashMap<String, Link>()
    private val seenKeys = LinkedHashSet<String>()
    private val deferred = ArrayList<Pair<String, JSONObject>>()
    private var lastPeers: List<Peer> = emptyList()
    private var incomingUntil = 0L
    private var transmitUntil = 0L
    private var lastTx = false
    private var lastIn = false
    private var errorReported = false
    private var signalingUp = false
    private var signalingUpSince = 0L
    private var signalingDownSince = 0L
    private var linkFailures = 0
    private var lastStatus: NetStatus? = null
    private var jitterTarget = 0.0
    private var cleanWindows = 0

    @Volatile private var audioMode = AudioQualityMode.DEFAULT
    @Volatile private var muted = false
    @Volatile private var boostPercent = BoostScale.DEFAULT_PERCENT

    fun start() = post { doStart() }

    fun stop() = post { doStop() }

    fun setMuted(value: Boolean) {
        muted = value
        post { localTrack?.setEnabled(!value) }
    }

    fun setAudioMode(mode: AudioQualityMode) {
        audioMode = mode
        post {
            jitterTarget = mode.minJitterDelayS
            cleanWindows = 0
            links.values.forEach(::applyAudioMode)
        }
    }

    fun setBoostPercent(percent: Int) {
        boostPercent = percent.coerceIn(0, BoostScale.MAX_PERCENT)
        post { links.values.forEach(::applyGain) }
    }

    private fun doStart() {
        if (started || stopped) return
        started = true
        try {
            if (!factoryInitialized) {
                PeerConnectionFactory.initialize(
                    PeerConnectionFactory.InitializationOptions.builder(appContext).createInitializationOptions()
                )
                factoryInitialized = true
            }

            val module = JavaAudioDeviceModule.builder(appContext)
                .setUseHardwareAcousticEchoCanceler(false)
                .setUseHardwareNoiseSuppressor(false)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioRecordErrorCallback(object : JavaAudioDeviceModule.AudioRecordErrorCallback {
                    override fun onWebRtcAudioRecordInitError(errorMessage: String?) = fail("Mikrofon: $errorMessage")
                    override fun onWebRtcAudioRecordStartError(
                        errorCode: JavaAudioDeviceModule.AudioRecordStartErrorCode?, errorMessage: String?
                    ) = fail("Mikrofon: $errorMessage")
                    override fun onWebRtcAudioRecordError(errorMessage: String?) = fail("Mikrofon: $errorMessage")
                })
                .setAudioTrackErrorCallback(object : JavaAudioDeviceModule.AudioTrackErrorCallback {
                    override fun onWebRtcAudioTrackInitError(errorMessage: String?) = fail("Speaker: $errorMessage")
                    override fun onWebRtcAudioTrackStartError(
                        errorCode: JavaAudioDeviceModule.AudioTrackStartErrorCode?, errorMessage: String?
                    ) = fail("Speaker: $errorMessage")
                    override fun onWebRtcAudioTrackError(errorMessage: String?) = fail("Speaker: $errorMessage")
                })
                .createAudioDeviceModule()
            adm = module

            val f = PeerConnectionFactory.builder().setAudioDeviceModule(module).createPeerConnectionFactory()
            factory = f

            val constraints = MediaConstraints().apply {
                mandatory.add(MediaConstraints.KeyValuePair("googEchoCancellation", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("googAutoGainControl", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("googHighpassFilter", "true"))
            }
            val source = f.createAudioSource(constraints)
            audioSource = source
            localTrack = f.createAudioTrack("mic-$selfId", source).also { it.setEnabled(!muted) }
        } catch (e: Throwable) {
            fail("Gagal memulai WebRTC: ${e.message}")
            doStop()
            return
        }

        signalingDownSince = SystemClock.elapsedRealtime()
        Log.i(TAG, "[$room] CONNECTING: memulai interkom internet, self=$selfId sesi=$session")
        updateStatus()
        signaling.announce(selfName, session)
        signaling.start()

        exec.scheduleWithFixedDelay(
            { guarded { heartbeat() } }, WebRtcConfig.HEARTBEAT_MS, WebRtcConfig.HEARTBEAT_MS, TimeUnit.MILLISECONDS
        )
        exec.scheduleWithFixedDelay(
            { guarded { maintenance() } }, WebRtcConfig.MAINTENANCE_MS, WebRtcConfig.MAINTENANCE_MS, TimeUnit.MILLISECONDS
        )
        exec.scheduleWithFixedDelay(
            { guarded { pollStats() } }, WebRtcConfig.STATS_MS, WebRtcConfig.STATS_MS, TimeUnit.MILLISECONDS
        )
    }

    private fun doStop() {
        if (stopped) return
        stopped = true
        Log.i(TAG, "[$room] DISCONNECTED: interkom internet dihentikan")
        signaling.stop()
        links.keys.toList().forEach { closeLink(it, notify = false) }
        links.clear()
        presence.clear()
        try { localTrack?.dispose() } catch (_: Throwable) { }
        try { audioSource?.dispose() } catch (_: Throwable) { }
        try { factory?.dispose() } catch (_: Throwable) { }
        try { adm?.release() } catch (_: Throwable) { }
        localTrack = null; audioSource = null; factory = null; adm = null
        lastPeers = emptyList()
        listener.onPeersChanged(emptyList())
        listener.onActivity(false, false)
        exec.shutdown()
    }

    private fun fail(message: String) {
        if (errorReported) return
        errorReported = true
        Log.e(TAG, "[$room] FAILED: $message")
        listener.onError(message)
    }

    private fun heartbeat() {
        signaling.announce(selfName, session)
    }

    private fun onClockReady(offset: Long) {
        clockOffset = offset
        if (clockReady) return
        clockReady = true
        Log.i(TAG, "[$room] jam server siap, selisih=${offset}ms")
        val pendingMessages = ArrayList(deferred)
        deferred.clear()
        pendingMessages.forEach { (key, msg) -> handleMessage(key, msg) }
        reconcile()
    }

    private fun serverNow() = System.currentTimeMillis() + clockOffset

    private fun isFresh(p: PeerInfo) = serverNow() - p.ts <= WebRtcConfig.PRESENCE_TTL_MS

    override fun onStateChanged(state: FirebaseSignaling.State, detail: String) {
        Log.i(TAG, "[$room] signaling $state: $detail")
    }

    override fun onFatal(message: String) = post { fail(message); doStop() }

    override fun onServerOffset(offsetMs: Long) = post { onClockReady(offsetMs) }

    override fun onConnectionChanged(connected: Boolean) = post {
        if (connected) {
            if (!signalingUp) signalingUpSince = SystemClock.elapsedRealtime()
            signalingUp = true
        } else if (signalingUp) {
            signalingUp = false
            signalingDownSince = SystemClock.elapsedRealtime()
        }
        listener.onSignalingChanged(connected)
        updateStatus()
    }

    override fun onPeerChanged(id: String, node: JSONObject?) = post {
        if (node == null) presence.remove(id) else putPresence(id, node)
        reconcile()
    }

    override fun onMessage(key: String, msg: JSONObject) = post { handleMessage(key, msg) }

    private fun putPresence(id: String, node: JSONObject) {
        if (id == selfId) return
        presence[id] = PeerInfo(
            id = id,
            name = node.optString("n", "Rider").ifBlank { "Rider" },
            session = node.optString("s", ""),
            ts = node.optLong("t", 0L)
        )
    }

    private fun reconcile() {
        if (!clockReady || stopped) return
        val fresh = presence.values.filter(::isFresh).associateBy { it.id }

        links.keys.toList().filter { it !in fresh }.forEach { closeLink(it) }

        for (p in fresh.values) {
            val link = links[p.id]
            if (selfId > p.id) {
                if (link == null || link.remoteSession != p.session) connect(p)
            } else if (link != null && link.remoteSession != p.session) {
                closeLink(p.id)
            }
        }
    }

    private fun maintenance() {
        if (!clockReady) {
            if (signalingUp && SystemClock.elapsedRealtime() - signalingUpSince > CLOCK_FALLBACK_MS) {
                Log.w(TAG, "[$room] jam server belum tersedia, memakai jam ponsel (selisih 0)")
                onClockReady(0L)
            }
            return
        }
        presence.entries.removeAll { !isFresh(it.value) }
        val now = SystemClock.elapsedRealtime()
        for (link in links.values.toList()) {
            val st = link.state
            val dead = st == PeerConnection.PeerConnectionState.FAILED ||
                st == PeerConnection.PeerConnectionState.CLOSED ||
                (st == PeerConnection.PeerConnectionState.DISCONNECTED &&
                    now - link.disconnectedAt > WebRtcConfig.DISCONNECT_GRACE_MS) ||
                (st != PeerConnection.PeerConnectionState.CONNECTED &&
                    now - link.createdAt > WebRtcConfig.CONNECT_TIMEOUT_MS)
            if (dead) {
                if (!link.everConnected) linkFailures++
                closeLink(link.peerId)
            }
        }
        adaptJitter()
        reconcile()
        updateStatus()
    }

    private fun updateStatus() {
        if (stopped) return
        val now = SystemClock.elapsedRealtime()
        val audioUp = links.values.any { it.state == PeerConnection.PeerConnectionState.CONNECTED }
        val status = when {
            audioUp -> NetStatus.CONNECTED
            !signalingUp ->
                if (now - signalingDownSince > WebRtcConfig.SIGNALING_FAIL_MS) NetStatus.FAILED else NetStatus.CONNECTING
            linkFailures >= WebRtcConfig.MAX_LINK_FAILURES -> NetStatus.FAILED
            links.isNotEmpty() -> NetStatus.CONNECTING
            presence.values.any(::isFresh) && clockReady -> NetStatus.CONNECTING
            else -> NetStatus.CONNECTED
        }
        if (status != lastStatus) {
            Log.i(TAG, "[$room] status $lastStatus -> $status (links=${links.size}, hadir=${presence.size})")
            lastStatus = status
            listener.onNetStatus(status)
        }
    }

    private fun applyAudioMode(link: Link) {
        try {
            val sender = link.sender
            val params = sender?.parameters
            if (sender != null && params != null && params.encodings.isNotEmpty()) {
                params.encodings[0].maxBitrateBps = audioMode.sendBitrateBps
                sender.setParameters(params)
            }
        } catch (_: Throwable) { }
        setJitterDelay(link, jitterTarget)
    }

    private fun setJitterDelay(link: Link, seconds: Double) {
        val receiver = link.receiver ?: return
        try {
            val m = receiver.javaClass.methods.firstOrNull {
                it.name == "setJitterBufferMinimumDelay" && it.parameterTypes.size == 1
            } ?: return
            val arg: Any = if (m.parameterTypes[0] == java.lang.Double.TYPE) seconds else java.lang.Double.valueOf(seconds)
            m.invoke(receiver, arg)
        } catch (_: Throwable) { }
    }

    private fun adaptJitter() {
        val mode = audioMode
        if (mode.maxJitterDelayS <= mode.minJitterDelayS) return
        var lost = 0L
        for (l in links.values) {
            if (l.state != PeerConnection.PeerConnectionState.CONNECTED) continue
            lost += max(0L, l.lostPackets - l.lostAtLastCheck)
            l.lostAtLastCheck = l.lostPackets
        }
        val before = jitterTarget
        if (lost >= WebRtcConfig.LOSS_RAISE_PACKETS) {
            jitterTarget = min(mode.maxJitterDelayS, jitterTarget + WebRtcConfig.JITTER_STEP_S)
            cleanWindows = 0
        } else if (++cleanWindows >= 3) {
            jitterTarget = max(mode.minJitterDelayS, jitterTarget - WebRtcConfig.JITTER_STEP_S)
            cleanWindows = 0
        }
        if (jitterTarget != before) links.values.forEach { setJitterDelay(it, jitterTarget) }
    }

    private fun buildRtcConfig(): PeerConnection.RTCConfiguration {
        val servers = ArrayList<PeerConnection.IceServer>()
        WebRtcConfig.STUN_URLS.forEach { servers += PeerConnection.IceServer.builder(it).createIceServer() }
        WebRtcConfig.TURN_SERVERS.forEach {
            servers += PeerConnection.IceServer.builder(it.url)
                .setUsername(it.username).setPassword(it.credential).createIceServer()
        }
        return PeerConnection.RTCConfiguration(servers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            iceCandidatePoolSize = 2
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
            iceTransportsType = PeerConnection.IceTransportsType.ALL
            tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.ENABLED
            candidateNetworkPolicy = PeerConnection.CandidateNetworkPolicy.ALL
        }
    }

    private fun newLink(peerId: String, name: String, remoteSession: String): Link? {
        val f = factory ?: return null
        val track = localTrack ?: return null
        closeLink(peerId, notify = false)

        val holder = arrayOfNulls<Link>(1)
        val observer = object : PcObserverAdapter() {
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
                Log.i(TAG, "[$room] ICE $peerId: $state")
            }

            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {
                Log.d(TAG, "[$room] ICE gathering $peerId: $state")
            }

            override fun onIceCandidate(candidate: IceCandidate?) {
                val c = candidate ?: return
                post {
                    val l = holder[0] ?: return@post
                    if (l.closed || links[peerId] !== l) return@post
                    sendSignal(peerId, "ice") {
                        put("d", c.sdp); put("m", c.sdpMid ?: ""); put("i", c.sdpMLineIndex)
                    }
                }
            }

            override fun onConnectionChange(newState: PeerConnection.PeerConnectionState?) {
                val s = newState ?: return
                post {
                    val l = holder[0] ?: return@post
                    if (l.closed) return@post
                    l.state = s
                    when (s) {
                        PeerConnection.PeerConnectionState.CONNECTED -> {
                            l.disconnectedAt = 0L
                            l.everConnected = true
                            linkFailures = 0
                            applyGain(l)
                            applyAudioMode(l)
                            notifyPeers()
                        }
                        PeerConnection.PeerConnectionState.DISCONNECTED -> {
                            l.disconnectedAt = SystemClock.elapsedRealtime()
                            notifyPeers()
                        }
                        PeerConnection.PeerConnectionState.FAILED,
                        PeerConnection.PeerConnectionState.CLOSED -> notifyPeers()
                        else -> Unit
                    }
                }
            }

            override fun onTrack(transceiver: RtpTransceiver?) {
                val remote = transceiver?.receiver?.track() as? AudioTrack ?: return
                post {
                    val l = holder[0] ?: return@post
                    if (l.closed) return@post
                    l.remoteTrack = remote
                    l.receiver = transceiver?.receiver
                    remote.setEnabled(true)
                    applyGain(l)
                    setJitterDelay(l, jitterTarget)
                }
            }
        }

        val pc = f.createPeerConnection(buildRtcConfig(), observer) ?: return null
        val link = Link(peerId, name, remoteSession, pc)
        holder[0] = link
        link.sender = pc.addTrack(track, listOf("intercom"))
        links[peerId] = link
        return link
    }

    private fun closeLink(peerId: String, notify: Boolean = true) {
        val link = links.remove(peerId) ?: return
        link.closed = true
        try { link.pc.close() } catch (_: Throwable) { }
        try { link.pc.dispose() } catch (_: Throwable) { }
        if (notify) notifyPeers()
    }

    private fun connect(p: PeerInfo) {
        val link = newLink(p.id, p.name, p.session) ?: return
        link.pc.createOffer(object : SdpAdapter() {
            override fun onCreateSuccess(desc: SessionDescription?) {
                val d = desc ?: return
                val tuned = SessionDescription(d.type, tuneOpus(d.description))
                post {
                    if (link.closed) return@post
                    link.pc.setLocalDescription(object : SdpAdapter() {
                        override fun onSetSuccess() = post {
                            if (!link.closed) sendSignal(p.id, "offer") { put("d", tuned.description) }
                        }
                        override fun onSetFailure(error: String?) = post { closeLink(p.id) }
                    }, tuned)
                }
            }
            override fun onCreateFailure(error: String?) = post { closeLink(p.id) }
        }, MediaConstraints())
    }

    private fun handleMessage(key: String, msg: JSONObject) {
        if (!clockReady) { deferred += key to msg; return }
        if (!seenKeys.add(key)) return
        if (seenKeys.size > 300) seenKeys.remove(seenKeys.first())
        signaling.deleteMessage(key)

        val ts = msg.optLong("ts", 0L)
        if (ts > 0 && serverNow() - ts > WebRtcConfig.MESSAGE_TTL_MS) return

        val from = msg.optString("f")
        val remoteSession = msg.optString("ss")
        if (from.isEmpty() || from == selfId || stopped) return
        presence[from]?.let { if (it.session.isNotEmpty() && it.session != remoteSession) return }

        when (msg.optString("ty")) {
            "offer" -> handleOffer(from, remoteSession, msg.optString("d"))
            "answer" -> handleAnswer(from, remoteSession, msg.optString("d"))
            "ice" -> handleIce(from, remoteSession, msg)
        }
    }

    private fun handleOffer(from: String, remoteSession: String, sdp: String) {
        if (sdp.isEmpty()) return
        val name = presence[from]?.name ?: "Rider"
        val link = newLink(from, name, remoteSession) ?: return
        link.pc.setRemoteDescription(object : SdpAdapter() {
            override fun onSetSuccess() = post {
                if (link.closed) return@post
                link.remoteReady = true
                flushIce(link)
                link.pc.createAnswer(object : SdpAdapter() {
                    override fun onCreateSuccess(desc: SessionDescription?) {
                        val d = desc ?: return
                        val tuned = SessionDescription(d.type, tuneOpus(d.description))
                        post {
                            if (link.closed) return@post
                            link.pc.setLocalDescription(object : SdpAdapter() {
                                override fun onSetSuccess() = post {
                                    if (!link.closed) sendSignal(from, "answer") { put("d", tuned.description) }
                                }
                                override fun onSetFailure(error: String?) = post { closeLink(from) }
                            }, tuned)
                        }
                    }
                    override fun onCreateFailure(error: String?) = post { closeLink(from) }
                }, MediaConstraints())
            }
            override fun onSetFailure(error: String?) = post { closeLink(from) }
        }, SessionDescription(SessionDescription.Type.OFFER, sdp))
    }

    private fun handleAnswer(from: String, remoteSession: String, sdp: String) {
        val link = links[from] ?: return
        if (link.remoteSession != remoteSession || sdp.isEmpty()) return
        if (link.pc.signalingState() != PeerConnection.SignalingState.HAVE_LOCAL_OFFER) return
        link.pc.setRemoteDescription(object : SdpAdapter() {
            override fun onSetSuccess() = post {
                if (link.closed) return@post
                link.remoteReady = true
                flushIce(link)
            }
            override fun onSetFailure(error: String?) = post { closeLink(from) }
        }, SessionDescription(SessionDescription.Type.ANSWER, sdp))
    }

    private fun handleIce(from: String, remoteSession: String, msg: JSONObject) {
        val link = links[from] ?: return
        if (link.remoteSession != remoteSession) return
        val candidate = IceCandidate(msg.optString("m"), msg.optInt("i"), msg.optString("d"))
        if (link.remoteReady) link.pc.addIceCandidate(candidate) else link.pendingIce += candidate
    }

    private fun flushIce(link: Link) {
        link.pendingIce.forEach { link.pc.addIceCandidate(it) }
        link.pendingIce.clear()
    }

    private fun sendSignal(to: String, type: String, fill: JSONObject.() -> Unit) {
        val msg = JSONObject().put("f", selfId).put("ss", session).put("ty", type).put("ts", serverNow())
        msg.fill()
        signaling.send(to, msg)
    }

    private fun applyGain(link: Link) {
        val gain = 10.0.pow(BoostScale.toDb(boostPercent) / 20.0).coerceAtMost(10.0)
        try { link.remoteTrack?.setVolume(gain) } catch (_: Throwable) { }
    }

    private fun notifyPeers() {
        val now = links.values
            .filter { it.state == PeerConnection.PeerConnectionState.CONNECTED }
            .map { Peer("net:${it.peerId}", it.name, it.peerId) }
            .sortedBy { it.id }
        if (now != lastPeers) {
            lastPeers = now
            listener.onPeersChanged(now)
        }
        updateStatus()
    }

    private fun pollStats() {
        val connected = links.values.filter { it.state == PeerConnection.PeerConnectionState.CONNECTED }
        if (connected.isEmpty()) {
            if (lastTx || lastIn) {
                lastTx = false
                lastIn = false
                listener.onActivity(false, false)
            }
            return
        }

        val transmitting = localTrack != null && !muted && localTrack!!.enabled()
        val incoming = connected.any { l -> l.remoteTrack?.enabled() == true }

        if (transmitting != lastTx || incoming != lastIn) {
            lastTx = transmitting
            lastIn = incoming
            listener.onActivity(transmitting, incoming)
        }
    }

    private fun tuneOpus(sdp: String): String {
        val lines = sdp.split("\r\n").toMutableList()
        val mLineIndex = lines.indexOfFirst { it.startsWith("m=audio") }
        if (mLineIndex != -1) {
            var opusPayload = ""
            for (line in lines) {
                if (line.startsWith("a=rtpmap:") && line.contains("opus/48000")) {
                    opusPayload = line.substringAfter("a=rtpmap:").substringBefore(" ")
                    break
                }
            }
            if (opusPayload.isNotEmpty()) {
                var fmtpIndex = -1
                for (i in lines.indices) {
                    if (lines[i].startsWith("a=fmtp:$opusPayload")) {
                        fmtpIndex = i
                        break
                    }
                }
                val bitrate = audioMode.sendBitrateBps
                val fmtpAddition = "; maxaveragebitrate=$bitrate; stereo=0"
                if (fmtpIndex != -1) {
                    lines[fmtpIndex] += fmtpAddition
                } else {
                    lines.add(mLineIndex + 1, "a=fmtp:$opusPayload maxaveragebitrate=$bitrate; stereo=0")
                }
            }
        }
        return lines.joinToString("\r\n")
    }

    private fun post(r: Runnable) {
        if (!exec.isShutdown) {
            try { exec.execute(r) } catch (_: RejectedExecutionException) { }
        }
    }

    private fun guarded(r: Runnable) {
        try { r.run() } catch (e: Throwable) { Log.e(TAG, "Error: ${e.message}", e) }
    }

    open class SdpAdapter : SdpObserver {
        override fun onCreateSuccess(desc: SessionDescription?) {}
        override fun onSetSuccess() {}
        override fun onCreateFailure(error: String?) {}
        override fun onSetFailure(error: String?) {}
    }

    open class PcObserverAdapter : PeerConnection.Observer {
        override fun onSignalingChange(newState: PeerConnection.SignalingState?) {}
        override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState?) {}
        override fun onIceConnectionReceivingChange(receiving: Boolean) {}
        override fun onIceGatheringChange(newState: PeerConnection.IceGatheringState?) {}
        override fun onIceCandidate(candidate: IceCandidate?) {}
        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
        override fun onAddStream(stream: MediaStream?) {}
        override fun onRemoveStream(stream: MediaStream?) {}
        override fun onDataChannel(dataChannel: DataChannel?) {}
        override fun onRenegotiationNeeded() {}
        override fun onAddTrack(receiver: RtpReceiver?, mediaStreams: Array<out MediaStream>?) {}
        override fun onTrack(transceiver: RtpTransceiver?) {}
    }

    companion object {
        private const val TAG = "WebRtcIntercom"
        private const val CLOCK_FALLBACK_MS = 4000L
        private var factoryInitialized = false
    }
}
package com.turing.rider.voice

import android.content.Context
import android.media.AudioAttributes
import android.os.SystemClock
import android.util.Log
import com.turing.rider.audio.BoostScale
import com.turing.rider.p2p.Peer
import org.json.JSONObject
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.RtpSender
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.audio.JavaAudioDeviceModule
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** Pengaturan WebRTC Interkom Internet. Tanpa server sendiri: STUN publik Google + signaling Firebase. */
object WebRtcConfig {
    val STUN_URLS = listOf(
        "stun:stun.l.google.com:19302",
        "stun:stun1.l.google.com:19302",
        "stun:stun2.l.google.com:19302"
    )

    data class TurnServer(val url: String, val username: String, val credential: String)
    val TURN_SERVERS: List<TurnServer> = emptyList()

    const val OPUS_CEILING_BPS = 64_000

    internal const val SIGNALING_FAIL_MS = 15_000L
    internal const val MAX_LINK_FAILURES = 2
    internal const val LOSS_RAISE_PACKETS = 5L
    internal const val JITTER_STEP_S = 0.25

    internal const val HEARTBEAT_MS = 15_000L
    internal const val PRESENCE_TTL_MS = 45_000L
    internal const val MESSAGE_TTL_MS = 30_000L
    internal const val MAINTENANCE_MS = 5_000L
    internal const val STATS_MS = 250L
    internal const val CONNECT_TIMEOUT_MS = 25_000L
    internal const val DISCONNECT_GRACE_MS = 8_000L
}

class WebRtcIntercomManager(
    context: Context,
    private val room: String,
    private val selfId: String,
    private val selfName: String,
    private val listener: Listener
) : FirebaseSignaling.Listener {

    interface Listener {
        fun onSignalingChanged(connected: Boolean)
        fun onPeersChanged(peers: List<Peer>)
        fun onNetStatus(status: NetStatus)
        fun onActivity(transmitting: Boolean, incoming: Boolean)
        fun onError(message: String)
    }

    private data class PeerInfo(val id: String, val name: String, val session: String, val ts: Long)

    private class Link(
        val peerId: String,
        val name: String,
        val remoteSession: String,
        val pc: PeerConnection
    ) {
        val createdAt = SystemClock.elapsedRealtime()
        var remoteReady = false
        val pendingIce = ArrayList<IceCandidate>()
        var remoteTrack: AudioTrack? = null
        var sender: RtpSender? = null
        var receiver: RtpReceiver? = null
        var everConnected = false
        var lostPackets = 0L
        var lostAtLastCheck = 0L
        var disconnectedAt = 0L
        var closed = false
        var lastInEnergy = -1.0
        var lastOutEnergy = -1.0
        @Volatile var state = PeerConnection.PeerConnectionState.NEW
        @Volatile var inActive = false
        @Volatile var outActive = false
    }

    private val appContext = context.applicationContext
    private val signaling = FirebaseSignaling(room, selfId, this)
    private val session = ByteArray(4).also { SecureRandom().nextBytes(it) }
        .joinToString("") { "%02x".format(it) }

    private val exec = Executors.newSingleThreadScheduledExecutor { Thread(it, "MyTuring-WebRtc") }

    private var started = false
    private var stopped = false
    private var factory: PeerConnectionFactory? = null
    private var adm: JavaAudioDeviceModule? = null
    private var audioSource: AudioSource? = null
    private var localTrack: AudioTrack? = null
    private var clockReady = false
    private var clockOffset = 0L
    private val presence = HashMap<String, PeerInfo>()
    private val links = HashMap<String, Link>()
    private val seenKeys = LinkedHashSet<String>()
    private val deferred = ArrayList<Pair<String, JSONObject>>()
    private var lastPeers: List<Peer> = emptyList()
    private var incomingUntil = 0L
    private var transmitUntil = 0L
    private var lastTx = false
    private var lastIn = false
    private var errorReported = false
    private var signalingUp = false
    private var signalingUpSince = 0L
    private var signalingDownSince = 0L
    private var linkFailures = 0
    private var lastStatus: NetStatus? = null
    private var jitterTarget = 0.0
    private var cleanWindows = 0

    @Volatile private var audioMode = AudioQualityMode.DEFAULT
    @Volatile private var muted = false
    @Volatile private var boostPercent = BoostScale.DEFAULT_PERCENT

    fun start() = post { doStart() }

    fun stop() = post { doStop() }

    fun setMuted(value: Boolean) {
        muted = value
        post { localTrack?.setEnabled(!value) }
    }

    fun setAudioMode(mode: AudioQualityMode) {
        audioMode = mode
        post {
            jitterTarget = mode.minJitterDelayS
            cleanWindows = 0
            links.values.forEach(::applyAudioMode)
        }
    }

    fun setBoostPercent(percent: Int) {
        boostPercent = percent.coerceIn(0, BoostScale.MAX_PERCENT)
        post { links.values.forEach(::applyGain) }
    }

    private fun doStart() {
        if (started || stopped) return
        started = true
        try {
            if (!factoryInitialized) {
                PeerConnectionFactory.initialize(
                    PeerConnectionFactory.InitializationOptions.builder(appContext).createInitializationOptions()
                )
                factoryInitialized = true
            }

            val module = JavaAudioDeviceModule.builder(appContext)
                .setUseHardwareAcousticEchoCanceler(false)
                .setUseHardwareNoiseSuppressor(false)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioRecordErrorCallback(object : JavaAudioDeviceModule.AudioRecordErrorCallback {
                    override fun onWebRtcAudioRecordInitError(errorMessage: String?) = fail("Mikrofon: $errorMessage")
                    override fun onWebRtcAudioRecordStartError(
                        errorCode: JavaAudioDeviceModule.AudioRecordStartErrorCode?, errorMessage: String?
                    ) = fail("Mikrofon: $errorMessage")
                    override fun onWebRtcAudioRecordError(errorMessage: String?) = fail("Mikrofon: $errorMessage")
                })
                .setAudioTrackErrorCallback(object : JavaAudioDeviceModule.AudioTrackErrorCallback {
                    override fun onWebRtcAudioTrackInitError(errorMessage: String?) = fail("Speaker: $errorMessage")
                    override fun onWebRtcAudioTrackStartError(
                        errorCode: JavaAudioDeviceModule.AudioTrackStartErrorCode?, errorMessage: String?
                    ) = fail("Speaker: $errorMessage")
                    override fun onWebRtcAudioTrackError(errorMessage: String?) = fail("Speaker: $errorMessage")
                })
                .createAudioDeviceModule()
            adm = module

            val f = PeerConnectionFactory.builder().setAudioDeviceModule(module).createPeerConnectionFactory()
            factory = f

            val constraints = MediaConstraints().apply {
                mandatory.add(MediaConstraints.KeyValuePair("googEchoCancellation", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("googAutoGainControl", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("googHighpassFilter", "true"))
            }
            val source = f.createAudioSource(constraints)
            audioSource = source
            localTrack = f.createAudioTrack("mic-$selfId", source).also { it.setEnabled(!muted) }
        } catch (e: Throwable) {
            fail("Gagal memulai WebRTC: ${e.message}")
            doStop()
            return
        }

        signalingDownSince = SystemClock.elapsedRealtime()
        Log.i(TAG, "[$room] CONNECTING: memulai interkom internet, self=$selfId sesi=$session")
        updateStatus()
        signaling.announce(selfName, session)
        signaling.start()

        exec.scheduleWithFixedDelay(
            { guarded { heartbeat() } }, WebRtcConfig.HEARTBEAT_MS, WebRtcConfig.HEARTBEAT_MS, TimeUnit.MILLISECONDS
        )
        exec.scheduleWithFixedDelay(
            { guarded { maintenance() } }, WebRtcConfig.MAINTENANCE_MS, WebRtcConfig.MAINTENANCE_MS, TimeUnit.MILLISECONDS
        )
        exec.scheduleWithFixedDelay(
            { guarded { pollStats() } }, WebRtcConfig.STATS_MS, WebRtcConfig.STATS_MS, TimeUnit.MILLISECONDS
        )
    }

    private fun doStop() {
        if (stopped) return
        stopped = true
        Log.i(TAG, "[$room] DISCONNECTED: interkom internet dihentikan")
        signaling.stop()
        links.keys.toList().forEach { closeLink(it, notify = false) }
        links.clear()
        presence.clear()
        try { localTrack?.dispose() } catch (_: Throwable) { }
        try { audioSource?.dispose() } catch (_: Throwable) { }
        try { factory?.dispose() } catch (_: Throwable) { }
        try { adm?.release() } catch (_: Throwable) { }
        localTrack = null; audioSource = null; factory = null; adm = null
        lastPeers = emptyList()
        listener.onPeersChanged(emptyList())
        listener.onActivity(false, false)
        exec.shutdown()
    }

    private fun fail(message: String) {
        if (errorReported) return
        errorReported = true
        Log.e(TAG, "[$room] FAILED: $message")
        listener.onError(message)
    }

    private fun heartbeat() {
        signaling.announce(selfName, session)
    }

    private fun onClockReady(offset: Long) {
        clockOffset = offset
        if (clockReady) return
        clockReady = true
        Log.i(TAG, "[$room] jam server siap, selisih=${offset}ms")
        val pendingMessages = ArrayList(deferred)
        deferred.clear()
        pendingMessages.forEach { (key, msg) -> handleMessage(key, msg) }
        reconcile()
    }

    private fun serverNow() = System.currentTimeMillis() + clockOffset

    private fun isFresh(p: PeerInfo) = serverNow() - p.ts <= WebRtcConfig.PRESENCE_TTL_MS

    override fun onStateChanged(state: FirebaseSignaling.State, detail: String) {
        Log.i(TAG, "[$room] signaling $state: $detail")
    }

    override fun onFatal(message: String) = post { fail(message); doStop() }

    override fun onServerOffset(offsetMs: Long) = post { onClockReady(offsetMs) }

    override fun onConnectionChanged(connected: Boolean) = post {
        if (connected) {
            if (!signalingUp) signalingUpSince = SystemClock.elapsedRealtime()
            signalingUp = true
        } else if (signalingUp) {
            signalingUp = false
            signalingDownSince = SystemClock.elapsedRealtime()
        }
        listener.onSignalingChanged(connected)
        updateStatus()
    }

    override fun onPeerChanged(id: String, node: JSONObject?) = post {
        if (node == null) presence.remove(id) else putPresence(id, node)
        reconcile()
    }

    override fun onMessage(key: String, msg: JSONObject) = post { handleMessage(key, msg) }

    private fun putPresence(id: String, node: JSONObject) {
        if (id == selfId) return
        presence[id] = PeerInfo(
            id = id,
            name = node.optString("n", "Rider").ifBlank { "Rider" },
            session = node.optString("s", ""),
            ts = node.optLong("t", 0L)
        )
    }

    private fun reconcile() {
        if (!clockReady || stopped) return
        val fresh = presence.values.filter(::isFresh).associateBy { it.id }

        links.keys.toList().filter { it !in fresh }.forEach { closeLink(it) }

        for (p in fresh.values) {
            val link = links[p.id]
            if (selfId > p.id) {
                if (link == null || link.remoteSession != p.session) connect(p)
            } else if (link != null && link.remoteSession != p.session) {
                closeLink(p.id)
            }
        }
    }

    private fun maintenance() {
        if (!clockReady) {
            if (signalingUp && SystemClock.elapsedRealtime() - signalingUpSince > CLOCK_FALLBACK_MS) {
                Log.w(TAG, "[$room] jam server belum tersedia, memakai jam ponsel (selisih 0)")
                onClockReady(0L)
            }
            return
        }
        presence.entries.removeAll { !isFresh(it.value) }
        val now = SystemClock.elapsedRealtime()
        for (link in links.values.toList()) {
            val st = link.state
            val dead = st == PeerConnection.PeerConnectionState.FAILED ||
                st == PeerConnection.PeerConnectionState.CLOSED ||
                (st == PeerConnection.PeerConnectionState.DISCONNECTED &&
                    now - link.disconnectedAt > WebRtcConfig.DISCONNECT_GRACE_MS) ||
                (st != PeerConnection.PeerConnectionState.CONNECTED &&
                    now - link.createdAt > WebRtcConfig.CONNECT_TIMEOUT_MS)
            if (dead) {
                if (!link.everConnected) linkFailures++
                closeLink(link.peerId)
            }
        }
        adaptJitter()
        reconcile()
        updateStatus()
    }

    private fun updateStatus() {
        if (stopped) return
        val now = SystemClock.elapsedRealtime()
        val audioUp = links.values.any { it.state == PeerConnection.PeerConnectionState.CONNECTED }
        val status = when {
            audioUp -> NetStatus.CONNECTED
            !signalingUp ->
                if (now - signalingDownSince > WebRtcConfig.SIGNALING_FAIL_MS) NetStatus.FAILED else NetStatus.CONNECTING
            linkFailures >= WebRtcConfig.MAX_LINK_FAILURES -> NetStatus.FAILED
            links.isNotEmpty() -> NetStatus.CONNECTING
            presence.values.any(::isFresh) && clockReady -> NetStatus.CONNECTING
            else -> NetStatus.CONNECTED
        }
        if (status != lastStatus) {
            Log.i(TAG, "[$room] status $lastStatus -> $status (links=${links.size}, hadir=${presence.size})")
            lastStatus = status
            listener.onNetStatus(status)
        }
    }

    private fun applyAudioMode(link: Link) {
        try {
            val sender = link.sender
            val params = sender?.parameters
            if (sender != null && params != null && params.encodings.isNotEmpty()) {
                params.encodings[0].maxBitrateBps = audioMode.sendBitrateBps
                sender.setParameters(params)
            }
        } catch (_: Throwable) { }
        setJitterDelay(link, jitterTarget)
    }

    private fun setJitterDelay(link: Link, seconds: Double) {
        val receiver = link.receiver ?: return
        try {
            val m = receiver.javaClass.methods.firstOrNull {
                it.name == "setJitterBufferMinimumDelay" && it.parameterTypes.size == 1
            } ?: return
            val arg: Any = if (m.parameterTypes[0] == java.lang.Double.TYPE) seconds else java.lang.Double.valueOf(seconds)
            m.invoke(receiver, arg)
        } catch (_: Throwable) { }
    }

    private fun adaptJitter() {
        val mode = audioMode
        if (mode.maxJitterDelayS <= mode.minJitterDelayS) return
        var lost = 0L
        for (l in links.values) {
            if (l.state != PeerConnection.PeerConnectionState.CONNECTED) continue
            lost += max(0L, l.lostPackets - l.lostAtLastCheck)
            l.lostAtLastCheck = l.lostPackets
        }
        val before = jitterTarget
        if (lost >= WebRtcConfig.LOSS_RAISE_PACKETS) {
            jitterTarget = min(mode.maxJitterDelayS, jitterTarget + WebRtcConfig.JITTER_STEP_S)
            cleanWindows = 0
        } else if (++cleanWindows >= 3) {
            jitterTarget = max(mode.minJitterDelayS, jitterTarget - WebRtcConfig.JITTER_STEP_S)
            cleanWindows = 0
        }
        if (jitterTarget != before) links.values.forEach { setJitterDelay(it, jitterTarget) }
    }

    private fun buildRtcConfig(): PeerConnection.RTCConfiguration {
        val servers = ArrayList<PeerConnection.IceServer>()
        WebRtcConfig.STUN_URLS.forEach { servers += PeerConnection.IceServer.builder(it).createIceServer() }
        WebRtcConfig.TURN_SERVERS.forEach {
            servers += PeerConnection.IceServer.builder(it.url)
                .setUsername(it.username).setPassword(it.credential).createIceServer()
        }
        return PeerConnection.RTCConfiguration(servers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            iceCandidatePoolSize = 2
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
            iceTransportsType = PeerConnection.IceTransportsType.ALL
            tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.ENABLED
            candidateNetworkPolicy = PeerConnection.CandidateNetworkPolicy.ALL
        }
    }

    private fun newLink(peerId: String, name: String, remoteSession: String): Link? {
        val f = factory ?: return null
        val track = localTrack ?: return null
        closeLink(peerId, notify = false)

        val holder = arrayOfNulls<Link>(1)
        val observer = object : PcObserverAdapter() {
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
                Log.i(TAG, "[$room] ICE $peerId: $state")
            }

            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {
                Log.d(TAG, "[$room] ICE gathering $peerId: $state")
            }

            override fun onIceCandidate(candidate: IceCandidate?) {
                val c = candidate ?: return
                post {
                    val l = holder[0] ?: return@post
                    if (l.closed || links[peerId] !== l) return@post
                    sendSignal(peerId, "ice") {
                        put("d", c.sdp); put("m", c.sdpMid ?: ""); put("i", c.sdpMLineIndex)
                    }
                }
            }

            override fun onConnectionChange(newState: PeerConnection.PeerConnectionState?) {
                val s = newState ?: return
                post {
                    val l = holder[0] ?: return@post
                    if (l.closed) return@post
                    l.state = s
                    when (s) {
                        PeerConnection.PeerConnectionState.CONNECTED -> {
                            l.disconnectedAt = 0L
                            l.everConnected = true
                            linkFailures = 0
                            applyGain(l)
                            applyAudioMode(l)
                            notifyPeers()
                        }
                        PeerConnection.PeerConnectionState.DISCONNECTED -> {
                            l.disconnectedAt = SystemClock.elapsedRealtime()
                            notifyPeers()
                        }
                        PeerConnection.PeerConnectionState.FAILED,
                        PeerConnection.PeerConnectionState.CLOSED -> notifyPeers()
                        else -> Unit
                    }
                }
            }

            override fun onTrack(transceiver: RtpTransceiver?) {
                val remote = transceiver?.receiver?.track() as? AudioTrack ?: return
                post {
                    val l = holder[0] ?: return@post
                    if (l.closed) return@post
                    l.remoteTrack = remote
                    l.receiver = transceiver?.receiver
                    remote.setEnabled(true)
                    applyGain(l)
                    setJitterDelay(l, jitterTarget)
                }
            }
        }

        val pc = f.createPeerConnection(buildRtcConfig(), observer) ?: return null
        val link = Link(peerId, name, remoteSession, pc)
        holder[0] = link
        link.sender = pc.addTrack(track, listOf("intercom"))
        links[peerId] = link
        return link
    }

    private fun closeLink(peerId: String, notify: Boolean = true) {
        val link = links.remove(peerId) ?: return
        link.closed = true
        try { link.pc.close() } catch (_: Throwable) { }
        try { link.pc.dispose() } catch (_: Throwable) { }
        if (notify) notifyPeers()
    }

    private fun connect(p: PeerInfo) {
        val link = newLink(p.id, p.name, p.session) ?: return
        link.pc.createOffer(object : SdpAdapter() {
            override fun onCreateSuccess(desc: SessionDescription?) {
                val d = desc ?: return
                val tuned = SessionDescription(d.type, tuneOpus(d.description))
                post {
                    if (link.closed) return@post
                    link.pc.setLocalDescription(object : SdpAdapter() {
                        override fun onSetSuccess() = post {
                            if (!link.closed) sendSignal(p.id, "offer") { put("d", tuned.description) }
                        }
                        override fun onSetFailure(error: String?) = post { closeLink(p.id) }
                    }, tuned)
                }
            }
            override fun onCreateFailure(error: String?) = post { closeLink(p.id) }
        }, MediaConstraints())
    }

    private fun handleMessage(key: String, msg: JSONObject) {
        if (!clockReady) { deferred += key to msg; return }
        if (!seenKeys.add(key)) return
        if (seenKeys.size > 300) seenKeys.remove(seenKeys.first())
        signaling.deleteMessage(key)

        val ts = msg.optLong("ts", 0L)
        if (ts > 0 && serverNow() - ts > WebRtcConfig.MESSAGE_TTL_MS) return

        val from = msg.optString("f")
        val remoteSession = msg.optString("ss")
        if (from.isEmpty() || from == selfId || stopped) return
        presence[from]?.let { if (it.session.isNotEmpty() && it.session != remoteSession) return }

        when (msg.optString("ty")) {
            "offer" -> handleOffer(from, remoteSession, msg.optString("d"))
            "answer" -> handleAnswer(from, remoteSession, msg.optString("d"))
            "ice" -> handleIce(from, remoteSession, msg)
        }
    }

    private fun handleOffer(from: String, remoteSession: String, sdp: String) {
        if (sdp.isEmpty()) return
        val name = presence[from]?.name ?: "Rider"
        val link = newLink(from, name, remoteSession) ?: return
        link.pc.setRemoteDescription(object : SdpAdapter() {
            override fun onSetSuccess() = post {
                if (link.closed) return@post
                link.remoteReady = true
                flushIce(link)
                link.pc.createAnswer(object : SdpAdapter() {
                    override fun onCreateSuccess(desc: SessionDescription?) {
                        val d = desc ?: return
                        val tuned = SessionDescription(d.type, tuneOpus(d.description))
                        post {
                            if (link.closed) return@post
                            link.pc.setLocalDescription(object : SdpAdapter() {
                                override fun onSetSuccess() = post {
                                    if (!link.closed) sendSignal(from, "answer") { put("d", tuned.description) }
                                }
                                override fun onSetFailure(error: String?) = post { closeLink(from) }
                            }, tuned)
                        }
                    }
                    override fun onCreateFailure(error: String?) = post { closeLink(from) }
                }, MediaConstraints())
            }
            override fun onSetFailure(error: String?) = post { closeLink(from) }
        }, SessionDescription(SessionDescription.Type.OFFER, sdp))
    }

    private fun handleAnswer(from: String, remoteSession: String, sdp: String) {
        val link = links[from] ?: return
        if (link.remoteSession != remoteSession || sdp.isEmpty()) return
        if (link.pc.signalingState() != PeerConnection.SignalingState.HAVE_LOCAL_OFFER) return
        link.pc.setRemoteDescription(object : SdpAdapter() {
            override fun onSetSuccess() = post {
                if (link.closed) return@post
                link.remoteReady = true
                flushIce(link)
            }
            override fun onSetFailure(error: String?) = post { closeLink(from) }
        }, SessionDescription(SessionDescription.Type.ANSWER, sdp))
    }

    private fun handleIce(from: String, remoteSession: String, msg: JSONObject) {
        val link = links[from] ?: return
        if (link.remoteSession != remoteSession) return
        val candidate = IceCandidate(msg.optString("m"), msg.optInt("i"), msg.optString("d"))
        if (link.remoteReady) link.pc.addIceCandidate(candidate) else link.pendingIce += candidate
    }

    private fun flushIce(link: Link) {
        link.pendingIce.forEach { link.pc.addIceCandidate(it) }
        link.pendingIce.clear()
    }

    private fun sendSignal(to: String, type: String, fill: JSONObject.() -> Unit) {
        val msg = JSONObject().put("f", selfId).put("ss", session).put("ty", type).put("ts", serverNow())
        msg.fill()
        signaling.send(to, msg)
    }

    private fun applyGain(link: Link) {
        val gain = 10.0.pow(BoostScale.toDb(boostPercent) / 20.0).coerceAtMost(10.0)
        try { link.remoteTrack?.setVolume(gain) } catch (_: Throwable) { }
    }

    private fun notifyPeers() {
        val now = links.values
            .filter { it.state == PeerConnection.PeerConnectionState.CONNECTED }
            .map { Peer("net:${it.peerId}", it.name, it.peerId) }
            .sortedBy { it.id }
        if (now != lastPeers) {
            lastPeers = now
            listener.onPeersChanged(now)
        }
        updateStatus()
    }

    private fun pollStats() {
        val connected = links.values.filter { it.state == PeerConnection.PeerConnectionState.CONNECTED }
        if (connected.isEmpty()) {
            if (lastTx || lastIn) {
                lastTx = false
                lastIn = false
                listener.onActivity(false, false)
            }
            return
        }

        val transmitting = localTrack != null && !muted && localTrack!!.enabled()
        val incoming = connected.any { l -> l.remoteTrack?.enabled() == true }

        if (transmitting != lastTx || incoming != lastIn) {
            lastTx = transmitting
            lastIn = incoming
            listener.onActivity(transmitting, incoming)
        }
    }

    private fun tuneOpus(sdp: String): String {
        val lines = sdp.split("\r\n").toMutableList()
        val mLineIndex = lines.indexOfFirst { it.startsWith("m=audio") }
        if (mLineIndex != -1) {
            var opusPayload = ""
            for (line in lines) {
                if (line.startsWith("a=rtpmap:") && line.contains("opus/48000")) {
                    opusPayload = line.substringAfter("a=rtpmap:").substringBefore(" ")
                    break
                }
            }
            if (opusPayload.isNotEmpty()) {
                var fmtpIndex = -1
                for (i in lines.indices) {
                    if (lines[i].startsWith("a=fmtp:$opusPayload")) {
                        fmtpIndex = i
                        break
                    }
                }
                val bitrate = audioMode.sendBitrateBps
                val fmtpAddition = "; maxaveragebitrate=$bitrate; stereo=0"
                if (fmtpIndex != -1) {
                    lines[fmtpIndex] += fmtpAddition
                } else {
                    lines.add(mLineIndex + 1, "a=fmtp:$opusPayload maxaveragebitrate=$bitrate; stereo=0")
                }
            }
        }
        return lines.joinToString("\r\n")
    }

    private fun post(r: Runnable) {
        if (!exec.isShutdown) {
            try { exec.execute(r) } catch (_: RejectedExecutionException) { }
        }
    }

    private fun guarded(r: Runnable) {
        try { r.run() } catch (e: Throwable) { Log.e(TAG, "Error: ${e.message}", e) }
    }

    open class SdpAdapter : SdpObserver {
        override fun onCreateSuccess(desc: SessionDescription?) {}
        override fun onSetSuccess() {}
        override fun onCreateFailure(error: String?) {}
        override fun onSetFailure(error: String?) {}
    }

    open class PcObserverAdapter : PeerConnection.Observer {
        override fun onSignalingChange(newState: PeerConnection.SignalingState?) {}
        override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState?) {}
        override fun onIceConnectionReceivingChange(receiving: Boolean) {}
        override fun onIceGatheringChange(newState: PeerConnection.IceGatheringState?) {}
        override fun onIceCandidate(candidate: IceCandidate?) {}
        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
        override fun onAddStream(stream: MediaStream?) {}
        override fun onRemoveStream(stream: MediaStream?) {}
        override fun onDataChannel(dataChannel: DataChannel?) {}
        override fun onRenegotiationNeeded() {}
        override fun onAddTrack(receiver: RtpReceiver?, mediaStreams: Array<out MediaStream>?) {}
        override fun onTrack(transceiver: RtpTransceiver?) {}
    }

    companion object {
        private const val TAG = "WebRtcIntercom"
        private const val CLOCK_FALLBACK_MS = 4000L
        private var factoryInitialized = false
    }
}
