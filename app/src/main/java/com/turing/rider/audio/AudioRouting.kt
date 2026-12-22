package com.turing.rider.audio

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CopyOnWriteArraySet

enum class RouteKind { PHONE, WIRED, BLUETOOTH }

enum class Unavailable { NONE, NO_DEVICE, NO_PERMISSION, FAILED }

/** Fase link Bluetooth SCO/HFP (mikrofon + speaker dua arah). */
enum class ScoPhase { OFF, CONNECTING, ACTIVE }

/** Satu pilihan perangkat di UI. [selected] = perangkat yang SEDANG dipakai (efektif), bukan sekadar yang diklik. */
data class RouteOption(
    val kind: RouteKind,
    val available: Boolean,
    val deviceName: String?,
    val selected: Boolean,
    val unavailable: Unavailable = Unavailable.NONE
)

data class RoutingState(
    val inputs: List<RouteOption> = emptyList(),
    val outputs: List<RouteOption> = emptyList(),
    /** true = pengguna sudah memilih sendiri; false = ikut sistem (perilaku lama, tidak ada routing yang dipaksa). */
    val inputExplicit: Boolean = false,
    val outputExplicit: Boolean = false,
    /** Pilihan pengguna yang sedang tidak tersedia (perangkat dilepas/BT putus/gagal) sehingga sementara dialihkan ke Phone. */
    val inputFallbackFrom: RouteKind? = null,
    val outputFallbackFrom: RouteKind? = null,
    val scoPhase: ScoPhase = ScoPhase.OFF,
    /** Perangkat yang BENAR-BENAR dipakai stream saat ini menurut Android (AudioRecord/AudioTrack.getRoutedDevice). */
    val routedInput: String? = null,
    val routedOutput: String? = null,
    /** Routing yang diminta belum dipakai sistem (setelah 2 kali percobaan ulang). */
    val inputMismatch: Boolean = false,
    val outputMismatch: Boolean = false,
    /** Pilihan Output tidak bisa diterapkan ke mesin audio yang sedang dipakai (batas teknis); output ikut sistem. */
    val outputRoutingUnsupported: Boolean = false
) {
    val scoActive: Boolean get() = scoPhase == ScoPhase.ACTIVE
}

/** Penerima routing: AudioEngine (Nearby/Hotspot) atau audio device module WebRTC (Internet). */
interface RouteSink {
    /** @return true bila Android menerima permintaan. null = diteruskan ke perangkat bawaan sistem. */
    fun setInput(device: AudioDeviceInfo?): Boolean
    fun setOutput(device: AudioDeviceInfo?): Boolean
    fun routedInput(): AudioDeviceInfo?
    fun routedOutput(): AudioDeviceInfo?
    /** false = penerima tidak bisa mengatur output (mis. refleksi WebRTC gagal): output ikut sistem. */
    val supportsOutput: Boolean get() = true
}

/**
 * Routing audio masuk/keluar memakai API resmi Android, satu sumber kebenaran untuk Nearby, Hotspot, Internet (WebRTC),
 * dan Music Sharing:
 *  - Deteksi : [AudioManager.getDevices], [AudioDeviceCallback], Android 12+ [AudioManager.getAvailableCommunicationDevices]
 *              (satu-satunya daftar yang akurat untuk perangkat yang BISA dipakai bicara dua arah), Android 8-11 profil
 *              BluetoothHeadset (HFP) untuk tahu ada headset yang punya mikrofon.
 *  - Terapkan: setPreferredDevice pada AudioRecord/AudioTrack/MediaPlayer lewat [RouteSink].
 *  - Bluetooth: mikrofon + speaker HFP dua arah lewat SCO. Android 12+ setCommunicationDevice + listener;
 *               Android 8-11 startBluetoothSco + broadcast status SCO. Ada mesin status (CONNECTING/ACTIVE), timeout,
 *               percobaan ulang, dan pemulihan saat link putus/tersambung lagi.
 *
 * Input dan output dipilih TERPISAH. Selama pengguna belum memilih, tidak ada routing yang dipaksa.
 */
object AudioRouting {
    private const val PREFS = "audio_routing"
    private const val KEY_IN = "input_choice"
    private const val KEY_OUT = "output_choice"
    private const val DEBOUNCE_MS = 350L
    private const val SCO_TIMEOUT_MS = 6_000L
    private const val SCO_MAX_TRIES = 3
    private const val VERIFY_DELAY_MS = 1_500L

    private lateinit var appContext: Context
    private lateinit var am: AudioManager
    private lateinit var prefs: android.content.SharedPreferences
    private val main = Handler(Looper.getMainLooper())
    private var inited = false

    private var inputChoice: RouteKind? = null
    private var outputChoice: RouteKind? = null

    // --- SCO
    private var scoPhase = ScoPhase.OFF
    private var scoTries = 0
    private var scoGaveUp = false
    private var modeChanged = false
    private var prevMode = AudioManager.MODE_NORMAL
    private var commListenerRegistered = false
    private var scoReceiverRegistered = false

    @Volatile private var intercomActive = false
    private var lastKey = ""
    private var activeSink: RouteSink? = null
    private var verifyAttempts = 0
    private var routedIn: String? = null
    private var routedOut: String? = null
    private var inMismatch = false
    private var outMismatch = false
    private var outUnsupported = false

    private var hfp: BluetoothHeadset? = null

    private val _state = MutableStateFlow(RoutingState())
    val state: StateFlow<RoutingState> = _state.asStateFlow()

    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    /** Dipanggil (thread utama) setiap routing efektif berubah. Dipakai AudioEngine, WebRTC, dan MusicService. */
    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }

    private fun notifyListeners() {
        listeners.forEach { try { it() } catch (_: Exception) { } }
    }

    // ---------------------------------------------------------------- init

    @Synchronized
    fun init(context: Context) {
        if (inited) return
        appContext = context.applicationContext
        am = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        inputChoice = prefs.getString(KEY_IN, null)?.let { runCatching { RouteKind.valueOf(it) }.getOrNull() }
        outputChoice = prefs.getString(KEY_OUT, null)?.let { runCatching { RouteKind.valueOf(it) }.getOrNull() }
        inited = true

        am.registerAudioDeviceCallback(object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                scoGaveUp = false; scoTries = 0 // perangkat baru/tersambung lagi: beri kesempatan baru
                scheduleRefresh()
            }
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = scheduleRefresh()
        }, main)

        startHfpProbe()
        refresh()
    }

    private val refreshRunnable = Runnable { refresh() }

    /** Gabungkan rentetan event colok/cabut/BT (sering datang beruntun) menjadi satu pembaruan. */
    private fun scheduleRefresh() {
        main.removeCallbacks(refreshRunnable)
        main.postDelayed(refreshRunnable, DEBOUNCE_MS)
    }

    fun chooseInput(kind: RouteKind) {
        synchronized(this) { inputChoice = kind; scoGaveUp = false; scoTries = 0; prefs.edit().putString(KEY_IN, kind.name).apply() }
        refresh()
    }

    fun chooseOutput(kind: RouteKind) {
        synchronized(this) { outputChoice = kind; scoGaveUp = false; scoTries = 0; prefs.edit().putString(KEY_OUT, kind.name).apply() }
        refresh()
    }

    /** Kembali ke "ikut sistem" (hapus pilihan pengguna). */
    fun resetToSystem() {
        synchronized(this) { inputChoice = null; outputChoice = null; prefs.edit().clear().apply() }
        refresh()
    }

    // ---------------------------------------------------------------- deteksi perangkat

    private fun inputsNow(): List<AudioDeviceInfo> = am.getDevices(AudioManager.GET_DEVICES_INPUTS).toList()
    private fun outputsNow(): List<AudioDeviceInfo> = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()

    private fun isScoType(t: Int) = t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
        (Build.VERSION.SDK_INT >= 31 && t == AudioDeviceInfo.TYPE_BLE_HEADSET)

    private fun isBtOutType(t: Int) = t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
        (Build.VERSION.SDK_INT >= 28 && t == AudioDeviceInfo.TYPE_HEARING_AID) ||
        (Build.VERSION.SDK_INT >= 31 && (t == AudioDeviceInfo.TYPE_BLE_HEADSET || t == AudioDeviceInfo.TYPE_BLE_SPEAKER))

    private fun isWiredType(t: Int) = t == AudioDeviceInfo.TYPE_WIRED_HEADSET || t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
        t == AudioDeviceInfo.TYPE_USB_HEADSET || t == AudioDeviceInfo.TYPE_USB_DEVICE

    private fun isWiredMicType(t: Int) = t == AudioDeviceInfo.TYPE_WIRED_HEADSET || t == AudioDeviceInfo.TYPE_USB_HEADSET ||
        t == AudioDeviceInfo.TYPE_USB_DEVICE

    private fun addr(d: AudioDeviceInfo?): String? =
        if (d != null && Build.VERSION.SDK_INT >= 28) d.address.takeIf { it.isNotBlank() } else null

    private fun name(d: AudioDeviceInfo?): String? = d?.productName?.toString()?.takeIf { it.isNotBlank() }

    private fun hasBtConnect(): Boolean = Build.VERSION.SDK_INT < 31 ||
        appContext.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    // --- HFP (Android 8-11 dan pelengkap): profil BluetoothHeadset memberi tahu headset yang punya jalur suara dua arah.
    private val hfpListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            if (profile == BluetoothProfile.HEADSET) { hfp = proxy as? BluetoothHeadset; scheduleRefresh() }
        }
        override fun onServiceDisconnected(profile: Int) {
            if (profile == BluetoothProfile.HEADSET) { hfp = null; scheduleRefresh() }
        }
    }

    private val hfpReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) { scheduleRefresh() }
    }

    private fun startHfpProbe() {
        if (!hasBtConnect()) return
        try {
            val adapter = (appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter ?: return
            adapter.getProfileProxy(appContext, hfpListener, BluetoothProfile.HEADSET)
            val f = IntentFilter().apply {
                addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
                addAction(BluetoothHeadset.ACTION_AUDIO_STATE_CHANGED)
            }
            registerSystemReceiver(hfpReceiver, f)
        } catch (_: SecurityException) { } catch (_: RuntimeException) { }
    }

    private fun registerSystemReceiver(r: BroadcastReceiver, f: IntentFilter) {
        if (Build.VERSION.SDK_INT >= 33) appContext.registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED)
        else appContext.registerReceiver(r, f)
    }

    private fun hfpDevices(): List<BluetoothDevice> = try {
        hfp?.connectedDevices.orEmpty()
    } catch (_: SecurityException) { emptyList() }

    private fun hfpName(): String? = try { hfpDevices().firstOrNull()?.name } catch (_: SecurityException) { null }

    /** Android 12+: perangkat SCO/BLE yang boleh jadi communication device (mikrofon+speaker dua arah). */
    private fun commDevice(): AudioDeviceInfo? =
        if (Build.VERSION.SDK_INT >= 31) am.availableCommunicationDevices.firstOrNull { isScoType(it.type) } else null

    private class BtMic(val device: AudioDeviceInfo?, val name: String?, val address: String?)

    /**
     * Mikrofon Bluetooth tersedia hanya bila ada jalur HFP/LE-headset:
     *  - Android 12+ : ada communication device bertipe SCO/BLE (A2DP-saja TIDAK dihitung: tidak punya mikrofon).
     *  - Android 8-11: ada headset terhubung di profil HFP dan sistem mengizinkan SCO di luar panggilan,
     *                  atau perangkat SCO sudah muncul di daftar input.
     */
    private fun btMic(ins: List<AudioDeviceInfo>): BtMic? {
        commDevice()?.let { return BtMic(it, name(it), addr(it)) }
        ins.firstOrNull { isScoType(it.type) }?.let { return BtMic(it, name(it), addr(it)) }
        if (Build.VERSION.SDK_INT < 31 && am.isBluetoothScoAvailableOffCall && hfpDevices().isNotEmpty()) {
            return BtMic(null, hfpName(), try { hfpDevices().firstOrNull()?.address } catch (_: SecurityException) { null })
        }
        return null
    }

    private fun inputOf(kind: RouteKind, ins: List<AudioDeviceInfo>): AudioDeviceInfo? = when (kind) {
        RouteKind.PHONE -> ins.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
        RouteKind.WIRED -> ins.firstOrNull { isWiredMicType(it.type) }
        RouteKind.BLUETOOTH -> btMic(ins)?.device ?: ins.firstOrNull { isScoType(it.type) }
    }

    /** Ada output Bluetooth berkualitas media (A2DP/LE speaker) selain jalur SCO? */
    private fun hasMediaBt(outs: List<AudioDeviceInfo>) = outs.any { isBtOutType(it.type) && it.type != AudioDeviceInfo.TYPE_BLUETOOTH_SCO &&
        !(Build.VERSION.SDK_INT >= 31 && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET) }

    private fun outputOf(kind: RouteKind, outs: List<AudioDeviceInfo>, sco: Boolean, micAddr: String?): AudioDeviceInfo? = when (kind) {
        RouteKind.PHONE -> outs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        RouteKind.WIRED -> outs.firstOrNull { isWiredType(it.type) }
        RouteKind.BLUETOOTH -> {
            val bt = outs.filter { isBtOutType(it.type) }
            val scoDevs = bt.filter { isScoType(it.type) }
            // Speaker SCO harus perangkat yang SAMA dengan mikrofon SCO (alamat sama) agar dua arah di headset yang sama.
            val scoDev = scoDevs.firstOrNull { micAddr != null && addr(it) == micAddr } ?: scoDevs.firstOrNull()
            val media = bt.firstOrNull { !isScoType(it.type) }
            if (sco) scoDev ?: media else media ?: scoDev
        }
    }

    private fun inputAvailable(kind: RouteKind, ins: List<AudioDeviceInfo>): Unavailable = when (kind) {
        RouteKind.PHONE -> Unavailable.NONE // mikrofon bawaan selalu ada
        RouteKind.WIRED -> if (inputOf(kind, ins) != null) Unavailable.NONE else Unavailable.NO_DEVICE
        RouteKind.BLUETOOTH -> when {
            btMic(ins) == null -> Unavailable.NO_DEVICE
            !hasBtConnect() -> Unavailable.NO_PERMISSION
            scoGaveUp -> Unavailable.FAILED
            else -> Unavailable.NONE
        }
    }

    private fun outputAvailable(kind: RouteKind, outs: List<AudioDeviceInfo>): Unavailable = when (kind) {
        RouteKind.PHONE -> Unavailable.NONE
        RouteKind.WIRED -> if (outputOf(kind, outs, false, null) != null) Unavailable.NONE else Unavailable.NO_DEVICE
        RouteKind.BLUETOOTH -> when {
            outputOf(kind, outs, false, null) == null -> Unavailable.NO_DEVICE
            !hasBtConnect() && Build.VERSION.SDK_INT >= 31 -> Unavailable.NO_PERMISSION
            else -> Unavailable.NONE
        }
    }

    // ---------------------------------------------------------------- evaluasi

    private class Eval(
        val state: RoutingState, val effIn: RouteKind, val effOut: RouteKind,
        val ins: List<AudioDeviceInfo>, val outs: List<AudioDeviceInfo>,
        val micAddr: String?, val wantSco: Boolean, val key: String
    )

    private fun evaluate(): Eval {
        val ins = inputsNow(); val outs = outputsNow()
        val inAv = RouteKind.values().associateWith { inputAvailable(it, ins) }
        val outAv = RouteKind.values().associateWith { outputAvailable(it, outs) }

        // "Ikut sistem": input = kabel bila ada (Android memakainya otomatis) lalu Phone; output = BT > kabel > Phone.
        val autoIn = if (inAv[RouteKind.WIRED] == Unavailable.NONE) RouteKind.WIRED else RouteKind.PHONE
        val autoOut = listOf(RouteKind.BLUETOOTH, RouteKind.WIRED).firstOrNull { outAv[it] == Unavailable.NONE } ?: RouteKind.PHONE

        val wantIn = inputChoice
        val wantOut = outputChoice
        val effIn = when {
            wantIn == null -> autoIn
            inAv[wantIn] == Unavailable.NONE -> wantIn
            else -> RouteKind.PHONE
        }
        val effOut = when {
            wantOut == null -> autoOut
            outAv[wantOut] == Unavailable.NONE -> wantOut
            else -> RouteKind.PHONE
        }
        val mic = btMic(ins)
        val micAddr = mic?.address
        // SCO dibutuhkan bila mikrofon BT dipilih, ATAU output BT dipilih padahal perangkat hanya punya jalur HFP (tanpa A2DP).
        val outNeedsSco = wantOut != null && effOut == RouteKind.BLUETOOTH && !hasMediaBt(outs)
        val wantSco = intercomActive && ((wantIn != null && effIn == RouteKind.BLUETOOTH) || outNeedsSco)
        val scoLike = scoPhase == ScoPhase.ACTIVE || wantSco

        fun inName(k: RouteKind): String? = when (k) {
            RouteKind.BLUETOOTH -> mic?.name
            else -> name(inputOf(k, ins))
        }
        val st = RoutingState(
            inputs = RouteKind.values().map {
                RouteOption(it, inAv[it] == Unavailable.NONE, inName(it), it == effIn, inAv[it] ?: Unavailable.NONE)
            },
            outputs = RouteKind.values().map {
                RouteOption(it, outAv[it] == Unavailable.NONE, name(outputOf(it, outs, scoLike, micAddr)), it == effOut, outAv[it] ?: Unavailable.NONE)
            },
            inputExplicit = wantIn != null,
            outputExplicit = wantOut != null,
            inputFallbackFrom = if (wantIn != null && effIn != wantIn) wantIn else null,
            outputFallbackFrom = if (wantOut != null && effOut != wantOut) wantOut else null,
            scoPhase = scoPhase,
            routedInput = routedIn, routedOutput = routedOut,
            inputMismatch = inMismatch, outputMismatch = outMismatch,
            outputRoutingUnsupported = outUnsupported
        )
        val key = "$wantIn|$wantOut|$effIn|$effOut|${inputOf(effIn, ins)?.id}|${outputOf(effOut, outs, scoLike, micAddr)?.id}|$wantSco|$scoPhase"
        return Eval(st, effIn, effOut, ins, outs, micAddr, wantSco, key)
    }

    @Synchronized
    private fun computeAndPublish(): Boolean {
        if (!inited) return false
        val e = evaluate()
        _state.value = e.state
        val changed = e.key != lastKey
        lastKey = e.key
        return changed
    }

    /** Muat ulang daftar perangkat; bila routing efektif berubah, beri tahu pendengar agar menerapkannya. */
    fun refresh() {
        if (computeAndPublish()) notifyListeners()
    }

    // ---------------------------------------------------------------- terapkan ke stream

    /** Dipanggil saat interkom mulai/berhenti (engine atau WebRTC): menentukan apakah link SCO boleh aktif. */
    @Synchronized
    fun setIntercomActive(active: Boolean) {
        intercomActive = active
        if (active) { scoGaveUp = false; scoTries = 0 }
        else {
            activeSink = null
            main.removeCallbacks(verifyRunnable)
            endSco()
            routedIn = null; routedOut = null; inMismatch = false; outMismatch = false; outUnsupported = false
        }
    }

    /** Kompatibilitas AudioEngine: terapkan ke AudioRecord/AudioTrack milik engine. */
    fun applyToStreams(record: AudioRecord?, track: AudioTrack?) = applyTo(StreamSink(record, track))

    /**
     * Terapkan routing ke [sink]. Aman dipanggil berulang. Tanpa pilihan eksplisit pengguna, stream dibiarkan mengikuti
     * sistem (perangkat pilihan = null) seperti perilaku sebelum fitur ini.
     */
    @Synchronized
    fun applyTo(sink: RouteSink) {
        if (!inited) return
        activeSink = sink
        val e = evaluate()
        val scoOk = setSco(e.wantSco)
        val scoUp = e.wantSco && scoOk
        val inDev = if (e.state.inputExplicit) {
            if (e.effIn == RouteKind.BLUETOOTH && !scoUp) null else inputOf(e.effIn, e.ins)
        } else null
        // Saat SCO belum aktif, output BT tetap null (ikut sistem) agar tidak menunjuk jalur yang belum ada.
        val outDev = if (e.state.outputExplicit) {
            if (e.effOut == RouteKind.BLUETOOTH && e.wantSco && !scoUp) null else outputOf(e.effOut, e.outs, scoUp, e.micAddr)
        } else null
        safe { sink.setInput(inDev) }
        safe { sink.setOutput(outDev) }
        outUnsupported = e.state.outputExplicit && !sink.supportsOutput
        _state.value = evaluate().state
        verifyAttempts = 0
        scheduleVerify()
    }

    /** Perangkat output untuk pemutar musik, atau null = biarkan sistem memilih. */
    @Synchronized
    fun musicOutputDevice(): AudioDeviceInfo? {
        if (!inited) return null
        val e = evaluate()
        if (!e.state.outputExplicit) return null
        // Output BT tanpa A2DP butuh link SCO; tanpa interkom aktif link itu tidak ada -> biarkan sistem memilih
        if (e.effOut == RouteKind.BLUETOOTH && !hasMediaBt(e.outs) && scoPhase != ScoPhase.ACTIVE) return null
        return outputOf(e.effOut, e.outs, scoPhase == ScoPhase.ACTIVE, e.micAddr)
    }

    private inline fun safe(block: () -> Unit) { try { block() } catch (_: RuntimeException) { } }

    // ---------------------------------------------------------------- verifikasi (apa yang benar-benar dipakai Android)

    private val verifyRunnable = Runnable { verify() }

    private fun scheduleVerify() {
        main.removeCallbacks(verifyRunnable)
        main.postDelayed(verifyRunnable, VERIFY_DELAY_MS)
    }

    @Synchronized
    private fun verify() {
        val sink = activeSink ?: return
        if (!inited) return
        val e = evaluate()
        val rIn = try { sink.routedInput() } catch (_: RuntimeException) { null }
        val rOut = try { sink.routedOutput() } catch (_: RuntimeException) { null }
        routedIn = name(rIn) ?: rIn?.let { typeName(it.type) }
        routedOut = name(rOut) ?: rOut?.let { typeName(it.type) }
        val wantIn = if (e.state.inputExplicit) inputOf(e.effIn, e.ins) else null
        val wantOut = if (e.state.outputExplicit) outputOf(e.effOut, e.outs, scoPhase == ScoPhase.ACTIVE, e.micAddr) else null
        // Hanya nilai tidak cocok bila perangkat diminta dan stream sudah punya rute (rute null = stream belum jalan)
        inMismatch = wantIn != null && rIn != null && rIn.id != wantIn.id && !(isScoType(rIn.type) && isScoType(wantIn.type))
        outMismatch = wantOut != null && rOut != null && rOut.id != wantOut.id && !(isScoType(rOut.type) && isScoType(wantOut.type))
        _state.value = evaluate().state
        if ((inMismatch || outMismatch) && verifyAttempts < 2) {
            verifyAttempts++
            safe { sink.setInput(wantIn) }
            safe { sink.setOutput(wantOut) }
            main.postDelayed(verifyRunnable, VERIFY_DELAY_MS)
        }
    }

    private fun typeName(t: Int) = when (t) {
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Mikrofon HP"
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Speaker HP"
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "Earpiece HP"
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET -> "Headset kabel"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth (HFP)"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth (A2DP)"
        else -> "Perangkat $t"
    }

    // ---------------------------------------------------------------- mesin status Bluetooth SCO

    private val scoTimeoutRunnable = Runnable { onScoTimeout() }

    private val commListener: Any? = if (Build.VERSION.SDK_INT >= 31) {
        AudioManager.OnCommunicationDeviceChangedListener { dev -> onCommDeviceChanged(dev) }
    } else null

    private val scoReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            val s = i?.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, -1) ?: return
            onLegacyScoState(s)
        }
    }

    /** Buka/tutup link. @return true bila link AKTIF (suara sudah mengalir lewat SCO) setelah panggilan. */
    @Synchronized
    private fun setSco(want: Boolean): Boolean {
        if (!inited) return false
        if (want) {
            if (scoGaveUp) return false
            if (scoPhase == ScoPhase.OFF) beginSco()
            return scoPhase == ScoPhase.ACTIVE
        }
        if (scoPhase != ScoPhase.OFF) endSco()
        return false
    }

    @Suppress("DEPRECATION")
    private fun beginSco() {
        if (!hasBtConnect()) return
        try {
            if (!modeChanged) { prevMode = am.mode; am.mode = AudioManager.MODE_IN_COMMUNICATION; modeChanged = true }
            if (Build.VERSION.SDK_INT >= 31) {
                val d = commDevice()
                if (d == null || !am.setCommunicationDevice(d)) { onScoFailedNow(); return }
                if (!commListenerRegistered) {
                    am.addOnCommunicationDeviceChangedListener(appContext.mainExecutor, commListener as AudioManager.OnCommunicationDeviceChangedListener)
                    commListenerRegistered = true
                }
                if (am.communicationDevice?.id == d.id) { onScoUp(); return }
            } else {
                if (!scoReceiverRegistered) {
                    registerSystemReceiver(scoReceiver, IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED))
                    scoReceiverRegistered = true
                }
                am.startBluetoothSco()
                am.isBluetoothScoOn = true
            }
            scoPhase = ScoPhase.CONNECTING
            main.removeCallbacks(scoTimeoutRunnable)
            main.postDelayed(scoTimeoutRunnable, SCO_TIMEOUT_MS)
        } catch (_: SecurityException) {
            onScoFailedNow()
        } catch (_: RuntimeException) {
            onScoFailedNow()
        }
    }

    @Synchronized
    private fun onScoUp() {
        main.removeCallbacks(scoTimeoutRunnable)
        val was = scoPhase
        scoPhase = ScoPhase.ACTIVE
        scoTries = 0
        if (was != ScoPhase.ACTIVE) main.post { refreshAfterSco() }
    }

    /** Link naik: perangkat SCO kini muncul di daftar dan stream perlu diarahkan ulang ke perangkat itu. */
    private fun refreshAfterSco() {
        computeAndPublish()
        notifyListeners()
    }

    private fun onScoFailedNow() {
        endScoLink()
        scoTries++
        if (scoTries >= SCO_MAX_TRIES) { scoGaveUp = true; main.post { computeAndPublish(); notifyListeners() } }
        else main.postDelayed({ scheduleRefreshAndNotify() }, 1_000)
    }

    private fun scheduleRefreshAndNotify() { computeAndPublish(); notifyListeners() }

    @Synchronized
    private fun onScoTimeout() {
        if (scoPhase != ScoPhase.CONNECTING) return
        onScoFailedNow()
    }

    @Synchronized
    private fun onCommDeviceChanged(dev: AudioDeviceInfo?) {
        if (Build.VERSION.SDK_INT < 31) return
        val isBt = dev != null && isScoType(dev.type)
        when {
            isBt && scoPhase == ScoPhase.CONNECTING -> onScoUp()
            !isBt && scoPhase == ScoPhase.ACTIVE -> {
                // Link dilepas sistem/headset (jauh, panggilan masuk, aplikasi lain): pulihkan selama masih diinginkan
                scoPhase = ScoPhase.OFF
                main.post { scheduleRefreshAndNotify() }
            }
        }
    }

    @Synchronized
    private fun onLegacyScoState(s: Int) {
        when (s) {
            AudioManager.SCO_AUDIO_STATE_CONNECTED -> if (scoPhase != ScoPhase.OFF) onScoUp()
            AudioManager.SCO_AUDIO_STATE_DISCONNECTED -> if (scoPhase == ScoPhase.ACTIVE) {
                scoPhase = ScoPhase.OFF
                try { @Suppress("DEPRECATION") am.stopBluetoothSco() } catch (_: RuntimeException) { }
                main.post { scheduleRefreshAndNotify() } // dicoba lagi bila masih diinginkan
            }
            AudioManager.SCO_AUDIO_STATE_ERROR -> if (scoPhase == ScoPhase.CONNECTING) onScoFailedNow()
        }
    }

    @Suppress("DEPRECATION")
    private fun endScoLink() {
        main.removeCallbacks(scoTimeoutRunnable)
        try {
            if (Build.VERSION.SDK_INT >= 31) am.clearCommunicationDevice()
            else { am.stopBluetoothSco(); am.isBluetoothScoOn = false }
        } catch (_: RuntimeException) { }
        scoPhase = ScoPhase.OFF
    }

    private fun endSco() {
        if (scoPhase != ScoPhase.OFF) endScoLink()
        if (modeChanged) {
            try { am.mode = prevMode } catch (_: RuntimeException) { }
            modeChanged = false
        }
    }

    /** AudioRecord/AudioTrack milik AudioEngine. */
    private class StreamSink(private val record: AudioRecord?, private val track: AudioTrack?) : RouteSink {
        override fun setInput(device: AudioDeviceInfo?) = record?.setPreferredDevice(device) ?: false
        override fun setOutput(device: AudioDeviceInfo?) = track?.setPreferredDevice(device) ?: false
        override fun routedInput(): AudioDeviceInfo? = record?.routedDevice
        override fun routedOutput(): AudioDeviceInfo? = track?.routedDevice
    }
}
