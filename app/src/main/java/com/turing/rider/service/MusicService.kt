package com.turing.rider.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.turing.rider.MainActivity
import com.turing.rider.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min

/**
 * Pemutar musik lokal (foreground service mediaPlayback) agar musik tetap jalan saat layar terkunci.
 *
 * Auto-ducking: saat [IntercomState.incomingVoice] true (ada suara rider masuk) volume musik turun
 * cepat ke [DUCK_LEVEL], lalu naik pelan setelah suara berhenti. Volume dasar mengikuti volume media ponsel.
 *
 * Kontrol dari luar lewat companion ([playIndex], [toggle], [next], [previous], [seekTo], [stop]);
 * daftar lagu dan status dibaca/ditulis lewat [MusicStateHolder].
 */
class MusicService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var audioManager: AudioManager

    private var player: MediaPlayer? = null
    private var prepared = false
    private var foregroundStarted = false
    private var focusRequest: AudioFocusRequest? = null
    private var resumeOnFocus = false

    private var duckFactor = 1f
    private var duckTarget = 1f

    private val audioAttributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                resumeOnFocus = false
                pausePlayback()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                resumeOnFocus = MusicStateHolder.state.value.playing
                pausePlayback()
            }
            // CAN_DUCK: berasal dari Interkom sendiri atau navigasi aplikasi lain; sistem/ducking kita yang menangani
            AudioManager.AUDIOFOCUS_GAIN -> if (resumeOnFocus) {
                resumeOnFocus = false
                resumePlayback()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        createChannel()

        // Target ducking: turun jika ada suara masuk DAN fitur ducking aktif
        scope.launch {
            combine(
                IntercomStateHolder.state.map { it.incomingVoice }.distinctUntilChanged(),
                MusicStateHolder.state.map { it.duckingEnabled }.distinctUntilChanged()
            ) { voice, enabled -> voice && enabled }
                .collect { duckTarget = if (it) DUCK_LEVEL else 1f }
        }
        // Naik/turun volume bertahap (cepat turun, pelan naik) agar terdengar halus
        scope.launch {
            while (isActive) {
                delay(DUCK_TICK_MS)
                stepDuck()
            }
        }
        scope.launch {
            while (isActive) {
                delay(500)
                publishPosition()
            }
        }
        // Mode putar berubah saat lagu berjalan: terapkan ulang ke pemutar aktif
        scope.launch {
            MusicStateHolder.state.map { it.playbackMode }.distinctUntilChanged().collect { applyLooping() }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY_INDEX -> {
                if (!ensureForeground()) {
                    MusicStateHolder.setError(getString(R.string.music_error_play))
                    stopSelf()
                    return START_NOT_STICKY
                }
                playIndex(intent?.getIntExtra(EXTRA_INDEX, 0) ?: 0)
            }
            ACTION_TOGGLE -> if (player != null) togglePlay() else stopSelfIfIdle()
            ACTION_NEXT -> if (player != null) skip(+1) else stopSelfIfIdle()
            ACTION_PREV -> if (player != null) skip(-1) else stopSelfIfIdle()
            ACTION_SEEK -> if (player != null) seek(intent?.getIntExtra(EXTRA_POSITION, 0) ?: 0) else stopSelfIfIdle()
            ACTION_STOP -> stopAll()
            else -> stopSelfIfIdle()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        releasePlayer()
        abandonFocus()
        MusicStateHolder.update { copy(active = false, playing = false, ducked = false) }
        super.onDestroy()
    }

    // ---------------------------------------------------------------- pemutaran

    private fun playIndex(index: Int) {
        val queue = MusicStateHolder.state.value.queue
        if (index !in queue.indices) {
            stopAll()
            return
        }
        releasePlayer()
        MusicStateHolder.update {
            copy(index = index, active = true, playing = false, positionMs = 0, durationMs = 0, error = null)
        }

        val mp = MediaPlayer()
        try {
            mp.setAudioAttributes(audioAttributes)
            mp.setWakeMode(applicationContext, PowerManager.PARTIAL_WAKE_LOCK)
            mp.setDataSource(applicationContext, Uri.parse(queue[index].uri))
            mp.setVolume(duckFactor, duckFactor)
            mp.isLooping = MusicStateHolder.state.value.playbackMode == PlaybackMode.REPEAT_ONE // gapless
            mp.setOnPreparedListener { p ->
                prepared = true
                MusicStateHolder.update { copy(durationMs = p.duration) }
                if (requestFocus()) {
                    p.start()
                    setPlaying(true)
                } else {
                    setPlaying(false)
                    MusicStateHolder.setError(getString(R.string.music_error_focus))
                }
            }
            mp.setOnCompletionListener { onTrackCompleted() }
            mp.setOnErrorListener { _, _, _ ->
                onPlayerError()
                true
            }
            player = mp
            prepared = false
            mp.prepareAsync()
        } catch (e: Exception) {
            try { mp.release() } catch (_: Exception) { }
            player = null
            onPlayerError()
        }
        refreshNotification()
    }

    private fun applyLooping() {
        val p = player ?: return
        try {
            p.isLooping = MusicStateHolder.state.value.playbackMode == PlaybackMode.REPEAT_ONE
        } catch (_: IllegalStateException) { }
    }

    /** Dipanggil saat lagu selesai (tidak terpanggil bila isLooping aktif). */
    private fun onTrackCompleted() {
        when (MusicStateHolder.state.value.playbackMode) {
            PlaybackMode.REPEAT_ONE -> restartCurrent()
            PlaybackMode.AUTO_NEXT -> skip(+1)
        }
    }

    /** Cadangan Repeat One: putar ulang lagu yang sama dari awal tanpa prepare ulang. */
    private fun restartCurrent() {
        val p = player ?: return
        try {
            p.seekTo(0)
            p.start()
            MusicStateHolder.update { copy(positionMs = 0) }
            setPlaying(true)
        } catch (_: IllegalStateException) {
            onPlayerError()
        }
    }

    private fun togglePlay() {
        val p = player ?: return
        if (!prepared) return
        try {
            if (p.isPlaying) {
                p.pause()
                resumeOnFocus = false
                setPlaying(false)
            } else resumePlayback()
        } catch (e: IllegalStateException) {
            onPlayerError()
        }
    }

    private fun resumePlayback() {
        val p = player ?: return
        if (!prepared) return
        try {
            if (requestFocus()) {
                p.start()
                setPlaying(true)
            } else {
                MusicStateHolder.setError(getString(R.string.music_error_focus))
            }
        } catch (e: IllegalStateException) {
            onPlayerError()
        }
    }

    private fun pausePlayback() {
        val p = player ?: return
        try {
            if (prepared && p.isPlaying) p.pause()
        } catch (_: IllegalStateException) { }
        setPlaying(false)
    }

    private fun skip(delta: Int) {
        val s = MusicStateHolder.state.value
        if (s.queue.isEmpty()) {
            stopAll()
            return
        }
        // "Sebelumnya" saat lagu sudah berjalan >3 detik = ulang dari awal
        if (delta < 0 && s.positionMs > RESTART_THRESHOLD_MS) {
            seek(0)
            return
        }
        playIndex((s.index + delta + s.queue.size) % s.queue.size)
    }

    private fun seek(positionMs: Int) {
        val p = player ?: return
        if (!prepared) return
        try {
            p.seekTo(positionMs.coerceIn(0, max(0, p.duration)))
            MusicStateHolder.update { copy(positionMs = positionMs) }
        } catch (_: IllegalStateException) { }
    }

    private fun stopAll() {
        releasePlayer()
        abandonFocus()
        MusicStateHolder.update { copy(active = false, playing = false, positionMs = 0, ducked = false) }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        foregroundStarted = false
        stopSelf()
    }

    private fun onPlayerError() {
        releasePlayer()
        MusicStateHolder.update { copy(playing = false, positionMs = 0) }
        MusicStateHolder.setError(getString(R.string.music_error_play))
        refreshNotification()
    }

    private fun releasePlayer() {
        player?.let {
            try { it.stop() } catch (_: Exception) { }
            try { it.release() } catch (_: Exception) { }
        }
        player = null
        prepared = false
    }

    private fun setPlaying(playing: Boolean) {
        MusicStateHolder.update { copy(playing = playing) }
        refreshNotification()
    }

    private fun stopSelfIfIdle() {
        if (!foregroundStarted) stopSelf()
    }

    // ---------------------------------------------------------------- ducking & posisi

    private fun stepDuck() {
        if (duckFactor == duckTarget) return
        duckFactor = if (duckTarget < duckFactor) {
            max(duckTarget, duckFactor - ATTACK_STEP)
        } else {
            min(duckTarget, duckFactor + RELEASE_STEP)
        }
        try {
            player?.setVolume(duckFactor, duckFactor)
        } catch (_: IllegalStateException) { }

        val ducked = duckFactor < 1f
        if (MusicStateHolder.state.value.ducked != ducked) MusicStateHolder.update { copy(ducked = ducked) }
    }

    private fun publishPosition() {
        val p = player ?: return
        if (!prepared) return
        try {
            if (p.isPlaying) {
                val pos = p.currentPosition
                MusicStateHolder.update { copy(positionMs = pos) }
            }
        } catch (_: IllegalStateException) { }
    }

    // ---------------------------------------------------------------- fokus audio

    private fun requestFocus(): Boolean {
        val req = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(audioAttributes)
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener(focusListener)
            .build()
            .also { focusRequest = it }
        return audioManager.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun abandonFocus() {
        focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        focusRequest = null
        resumeOnFocus = false
    }

    // ---------------------------------------------------------------- foreground & notifikasi

    private fun ensureForeground(): Boolean {
        if (foregroundStarted) return true
        return try {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
            foregroundStarted = true
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun refreshNotification() {
        if (!foregroundStarted) return
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification())
    }

    private fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID, getString(R.string.music_channel_name), NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.music_channel_desc)
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(): android.app.Notification {
        val s = MusicStateHolder.state.value
        val openApp = PendingIntent.getActivity(
            this, 10,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_library_music)
            .setContentTitle(s.current?.title ?: getString(R.string.music_title))
            .setContentText(getString(if (s.playing) R.string.music_notif_playing else R.string.music_notif_paused))
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(R.drawable.ic_skip_previous, getString(R.string.music_prev), actionIntent(ACTION_PREV, 11))
            .addAction(
                if (s.playing) R.drawable.ic_pause else R.drawable.ic_play,
                getString(if (s.playing) R.string.music_pause else R.string.music_play),
                actionIntent(ACTION_TOGGLE, 12)
            )
            .addAction(R.drawable.ic_skip_next, getString(R.string.music_next), actionIntent(ACTION_NEXT, 13))
            .addAction(0, getString(R.string.intercom_notif_stop), actionIntent(ACTION_STOP, 14))
            .build()
    }

    private fun actionIntent(action: String, requestCode: Int): PendingIntent =
        PendingIntent.getService(
            this, requestCode,
            Intent(this, MusicService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    // ---------------------------------------------------------------- API luar

    companion object {
        private const val ACTION_PLAY_INDEX = "com.turing.rider.action.MUSIC_PLAY_INDEX"
        private const val ACTION_TOGGLE = "com.turing.rider.action.MUSIC_TOGGLE"
        private const val ACTION_NEXT = "com.turing.rider.action.MUSIC_NEXT"
        private const val ACTION_PREV = "com.turing.rider.action.MUSIC_PREV"
        private const val ACTION_SEEK = "com.turing.rider.action.MUSIC_SEEK"
        private const val ACTION_STOP = "com.turing.rider.action.MUSIC_STOP"
        private const val EXTRA_INDEX = "index"
        private const val EXTRA_POSITION = "position"

        private const val CHANNEL_ID = "myturing_music"
        private const val NOTIFICATION_ID = 1002

        /** Volume musik saat ada suara rider masuk (0,2 = sekitar -14 dB). */
        private const val DUCK_LEVEL = 0.2f
        private const val DUCK_TICK_MS = 30L
        private const val ATTACK_STEP = 0.2f      // turun penuh dalam ±150 ms
        private const val RELEASE_STEP = 0.04f    // naik penuh dalam ±750 ms
        private const val RESTART_THRESHOLD_MS = 3_000

        /** Mulai memutar lagu ke-[index] dari antrean di [MusicStateHolder]. Panggil saat aplikasi di latar depan. */
        fun playIndex(context: Context, index: Int) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, MusicService::class.java).setAction(ACTION_PLAY_INDEX).putExtra(EXTRA_INDEX, index)
            )
        }

        fun toggle(context: Context) = send(context, ACTION_TOGGLE)
        fun next(context: Context) = send(context, ACTION_NEXT)
        fun previous(context: Context) = send(context, ACTION_PREV)
        fun stop(context: Context) = send(context, ACTION_STOP)
        fun seekTo(context: Context, positionMs: Int) =
            send(context, ACTION_SEEK) { putExtra(EXTRA_POSITION, positionMs) }

        private fun send(context: Context, action: String, extras: Intent.() -> Unit = {}) {
            context.startService(Intent(context, MusicService::class.java).setAction(action).apply(extras))
        }
    }
}
