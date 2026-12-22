package com.turing.rider.audio

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.LoudnessEnhancer
import android.media.audiofx.NoiseSuppressor
import android.os.Process
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.max

/**
 * Mesin audio full-duplex untuk interkom.
 *
 *  Mikrofon -> AudioRecord (VOICE_COMMUNICATION + AEC + NS) -> [Listener.onCapturedFrame]
 *  [playFrame] (audio rider lain) -> PeerMixer -> AudioTrack (USAGE_MEDIA, speaker) + LoudnessEnhancer
 *
 * Aturan pakai:
 *  - Butuh izin RECORD_AUDIO sebelum [start].
 *  - [Listener.onCapturedFrame] dipanggil dari thread audio: harus cepat dan tidak memblokir.
 *  - [playFrame] boleh dipanggil dari thread mana pun.
 *  - [start]/[stop] sebaiknya dipanggil dari service/thread latar, bukan UI thread.
 */
class AudioEngine(
    context: Context,
    private val listener: Listener
) {
    interface Listener {
        /** Satu frame PCM 16-bit LE mono 16 kHz ([AudioConfig.FRAME_BYTES] byte). */
        fun onCapturedFrame(pcm: ByteArray)
        fun onError(message: String)
    }

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val mixer = PeerMixer()

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    /** true saat mikrofon sedang mengirim suara (berguna untuk indikator "Berbicara"). */
    private val _isTransmitting = MutableStateFlow(false)
    val isTransmitting: StateFlow<Boolean> = _isTransmitting.asStateFlow()

    private val _effects = MutableStateFlow(EffectStatus())
    val effects: StateFlow<EffectStatus> = _effects.asStateFlow()

    /**
     * true saat ada suara rider lain yang sedang terdengar (dengan jeda 600 ms agar tidak berkedip).
     * Dipakai pemutar musik untuk auto-ducking.
     */
    private val _incomingVoice = MutableStateFlow(false)
    val incomingVoice: StateFlow<Boolean> = _incomingVoice.asStateFlow()

    /** Bisukan mikrofon (tetap menerima suara rider lain). */
    @Volatile var muted: Boolean = false

    /** true = hanya kirim saat ada suara (hemat bandwidth, kurangi derau); false = mikrofon selalu terbuka. */
    @Volatile var voiceActivation: Boolean = true

    /** Ambang RMS (0..32767) untuk mendeteksi suara bicara. Naikkan jika derau angin ikut terkirim. */
    @Volatile var voiceThresholdRms: Int = 500

    @Volatile private var running = false
    private var boostPercent = BoostScale.DEFAULT_PERCENT

    private var record: AudioRecord? = null
    private var track: AudioTrack? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var loudness: LoudnessEnhancer? = null
    private var focusRequest: AudioFocusRequest? = null
    private var captureThread: Thread? = null
    private var playbackThread: Thread? = null

    // ---------------------------------------------------------------- kontrol

    @Synchronized
    fun start(): Boolean {
        if (running) return true
        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            listener.onError("Izin mikrofon belum diberikan")
            return false
        }
        try {
            val rec = buildRecorder()
            val trk = buildTrack()
            record = rec
            track = trk
            attachEffects(rec, trk)
            requestFocus()
            // Routing perangkat pilihan pengguna (Phone/Kabel/Bluetooth). Tanpa pilihan eksplisit = ikut sistem.
            AudioRouting.init(appContext)
            AudioRouting.setIntercomActive(true)
            AudioRouting.applyToStreams(rec, trk)
            AudioRouting.addListener(routeListener)

            rec.startRecording()
            if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                error("Mikrofon sedang dipakai aplikasi lain")
            }
            trk.play()

            running = true
            captureThread = Thread({ captureLoop(rec) }, "Turing-AudioCapture").also { it.start() }
            playbackThread = Thread({ playbackLoop(trk) }, "Turing-AudioPlayback").also { it.start() }
            _isRunning.value = true
            return true
        } catch (e: Exception) {
            releaseAll()
            listener.onError(e.message ?: "Gagal memulai audio")
            return false
        }
    }

    @Synchronized
    fun stop() {
        if (!running && record == null && track == null) return
        running = false
        try { record?.stop() } catch (_: IllegalStateException) { }

        // Thread keluar sendiri karena running=false; read/write yang sedang menunggu akan selesai.
        val self = Thread.currentThread()
        captureThread?.takeIf { it !== self }?.join(1_000)
        playbackThread?.takeIf { it !== self }?.join(1_000)
        captureThread = null
        playbackThread = null

        releaseAll()
        mixer.clear()
        _isRunning.value = false
        _isTransmitting.value = false
        _incomingVoice.value = false
        _effects.value = EffectStatus()
    }

    /**
     * Penguatan volume suara rider: 0..300% (0 = normal, 300% = +24 dB).
     * Berlaku langsung, juga saat engine sedang berjalan. Hanya memengaruhi suara interkom,
     * bukan musik.
     */
    @Synchronized
    fun setBoostPercent(percent: Int) {
        boostPercent = percent.coerceIn(0, BoostScale.MAX_PERCENT)
        applyBoost()
    }

    fun getBoostPercent(): Int = boostPercent

    private val routeListener: () -> Unit = { applyRouting() }

    /** Terapkan ulang routing input/output (perangkat dicolok/dicabut, BT tersambung/putus, atau pilihan pengguna berubah). */
    @Synchronized
    fun applyRouting() {
        if (running) AudioRouting.applyToStreams(record, track)
    }

    /** Masukkan audio dari rider [peerId] (PCM 16-bit LE mono 16 kHz, kelipatan 640 byte). */
    fun playFrame(peerId: String, pcm: ByteArray) {
        if (!running) return
        var offset = 0
        while (offset + AudioConfig.FRAME_BYTES <= pcm.size) {
            val frame = ShortArray(AudioConfig.FRAME_SAMPLES)
            Pcm.bytesToShorts(pcm, offset, frame)
            mixer.push(peerId, frame)
            offset += AudioConfig.FRAME_BYTES
        }
    }

    fun removePeer(peerId: String) = mixer.remove(peerId)

    // ---------------------------------------------------------------- setup

    @SuppressLint("MissingPermission")
    private fun buildRecorder(): AudioRecord {
        val minBuf = AudioRecord.getMinBufferSize(
            AudioConfig.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        check(minBuf > 0) { "Format mikrofon tidak didukung perangkat ini" }

        val rec = AudioRecord.Builder()
            // VOICE_COMMUNICATION: jalur suara yang di-tuning perangkat untuk AEC/NS
            .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(AudioConfig.SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .build()
            )
            .setBufferSizeInBytes(max(minBuf * 2, AudioConfig.FRAME_BYTES * 8))
            .build()
        check(rec.state == AudioRecord.STATE_INITIALIZED) { "Mikrofon gagal diinisialisasi" }
        return rec
    }

    private fun buildTrack(): AudioTrack {
        val minBuf = AudioTrack.getMinBufferSize(
            AudioConfig.SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        check(minBuf > 0) { "Format speaker tidak didukung perangkat ini" }

        val trk = AudioTrack.Builder()
            // USAGE_MEDIA: keluar lewat speaker/headset dengan volume media (bisa sangat keras)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(AudioConfig.SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            // Buffer speaker sekecil mungkin (2 frame = 40 ms, atau minimum perangkat): tiap frame
            // tambahan di sini menjadi keterlambatan suara yang terdengar.
            .setBufferSizeInBytes(max(minBuf, AudioConfig.FRAME_BYTES * 2))
            .build()
        check(trk.state == AudioTrack.STATE_INITIALIZED) { "Speaker gagal diinisialisasi" }
        return trk
    }

    private fun attachEffects(rec: AudioRecord, trk: AudioTrack) {
        val micSession = rec.audioSessionId

        echoCanceler = if (AcousticEchoCanceler.isAvailable()) {
            AcousticEchoCanceler.create(micSession)?.also { it.setEnabled(true) }
        } else null

        noiseSuppressor = if (NoiseSuppressor.isAvailable()) {
            NoiseSuppressor.create(micSession)?.also { it.setEnabled(true) }
        } else null

        loudness = try {
            LoudnessEnhancer(trk.audioSessionId)
        } catch (e: RuntimeException) {
            null
        }
        applyBoost()

        _effects.value = EffectStatus(
            echoCanceler = echoCanceler?.enabled == true,
            noiseSuppressor = noiseSuppressor?.enabled == true,
            loudnessEnhancer = loudness != null
        )
    }

    private fun applyBoost() {
        try {
            loudness?.let {
                it.setTargetGain(BoostScale.toMillibel(boostPercent))
                it.setEnabled(boostPercent > 0)
            }
        } catch (_: RuntimeException) { /* efek tidak mendukung gain ini */ }
    }

    /** Minta musik/aplikasi lain merendahkan volume saat interkom aktif. */
    private fun requestFocus() {
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setOnAudioFocusChangeListener { /* interkom tetap berjalan apa pun yang terjadi */ }
            .build()
        audioManager.requestAudioFocus(req)
        focusRequest = req
    }

    private fun releaseAll() {
        AudioRouting.removeListener(routeListener)
        AudioRouting.setIntercomActive(false) // tutup link mikrofon Bluetooth bila dibuka
        echoCanceler?.release(); echoCanceler = null
        noiseSuppressor?.release(); noiseSuppressor = null
        loudness?.release(); loudness = null

        record?.let {
            try { it.stop() } catch (_: IllegalStateException) { }
            it.release()
        }
        record = null

        track?.let {
            try { it.stop() } catch (_: IllegalStateException) { }
            it.release()
        }
        track = null

        focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        focusRequest = null
    }

    // ---------------------------------------------------------------- thread audio

    private fun captureLoop(rec: AudioRecord) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val frame = ShortArray(AudioConfig.FRAME_SAMPLES)
        var hangover = 0

        while (running) {
            var filled = 0
            while (filled < frame.size && running) {
                val n = rec.read(frame, filled, frame.size - filled)
                if (n < 0) {
                    fail("Mikrofon terputus")
                    return
                }
                filled += n
            }
            if (!running) break

            if (Pcm.rms(frame) >= voiceThresholdRms) hangover = HANGOVER_FRAMES
            else if (hangover > 0) hangover--

            val transmit = !muted && (!voiceActivation || hangover > 0)
            _isTransmitting.value = transmit
            if (transmit) listener.onCapturedFrame(Pcm.shortsToBytes(frame))
        }
    }

    private fun playbackLoop(trk: AudioTrack) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val out = ShortArray(AudioConfig.FRAME_SAMPLES)
        var voiceHangover = 0

        while (running) {
            val active = mixer.mixInto(out) // senyap jika tidak ada yang bicara; write() memberi ritme 20 ms

            // Deteksi suara masuk untuk auto-ducking musik
            if (active > 0 && Pcm.rms(out) >= INCOMING_VOICE_RMS) voiceHangover = INCOMING_HANGOVER_FRAMES
            else if (voiceHangover > 0) voiceHangover--
            val incoming = voiceHangover > 0
            if (_incomingVoice.value != incoming) _incomingVoice.value = incoming

            val n = trk.write(out, 0, out.size)
            if (n < 0) {
                fail("Speaker terputus")
                return
            }
        }
    }

    /** Dipanggil dari thread audio: matikan engine di thread lain agar tidak join diri sendiri. */
    private fun fail(message: String) {
        if (!running) return
        running = false
        Thread { stop() }.start()
        listener.onError(message)
    }

    private companion object {
        const val HANGOVER_FRAMES = 400 / AudioConfig.FRAME_MS // tetap kirim 400 ms setelah suara berhenti
        const val INCOMING_VOICE_RMS = 250                      // ambang suara masuk (0..32767)
        const val INCOMING_HANGOVER_FRAMES = 600 / AudioConfig.FRAME_MS // musik kembali naik 600 ms setelah hening
    }
}
