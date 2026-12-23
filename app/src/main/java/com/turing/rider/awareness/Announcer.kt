package com.turing.rider.awareness

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import com.turing.rider.audio.AudioRouting
import java.io.File
import java.util.Locale

/**
 * Pembaca pengumuman suara. TTS TIDAK diputar langsung oleh mesin TTS (yang mengabaikan pilihan Output Device);
 * teks disintesis ke file lalu diputar lewat MediaPlayer dengan perangkat output dari [AudioRouting.musicOutputDevice],
 * jadi pengumuman keluar di speaker/headset kabel/Bluetooth yang sama dengan pilihan pengguna.
 * Antrean pendek: bila menumpuk, yang paling lama dibuang (pengumuman basi tidak berguna di jalan).
 */
object Announcer {
    private const val TAG = "Announcer"
    private const val MAX_QUEUE = 3
    private const val DUPLICATE_MS = 5_000L

    private lateinit var appContext: Context
    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    @Volatile var ready = false
        private set
    private var initStarted = false

    private val queue = ArrayDeque<String>()
    private var busy = false
    private var player: MediaPlayer? = null
    private var counter = 0
    private val lastSaid = HashMap<String, Long>()

    @Synchronized
    fun init(context: Context) {
        if (initStarted) return
        initStarted = true
        appContext = context.applicationContext
        tts = TextToSpeech(appContext) { status ->
            if (status != TextToSpeech.SUCCESS) { Log.w(TAG, "TTS gagal init: $status"); return@TextToSpeech }
            val t = tts ?: return@TextToSpeech
            val r = t.setLanguage(Locale("id", "ID"))
            if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                Log.w(TAG, "Suara Indonesia belum tersedia, memakai bahasa bawaan perangkat")
                t.language = Locale.getDefault()
            }
            t.setAudioAttributes(attrs())
            t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) { main.post { playFile(utteranceId) } }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) { main.post { finishCurrent(utteranceId) } }
            })
            ready = true
            main.post { pump() }
        }
    }

    private fun attrs() = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    /** Masukkan pengumuman ke antrean. Pengumuman identik dalam 5 detik diabaikan. */
    fun speak(text: String) {
        main.post {
            val now = System.currentTimeMillis()
            if (now - (lastSaid[text] ?: 0L) < DUPLICATE_MS) return@post
            lastSaid[text] = now
            queue.addLast(text)
            while (queue.size > MAX_QUEUE) queue.removeFirst()
            pump()
        }
    }

    private fun pump() {
        if (busy || !ready) return
        val text = queue.removeFirstOrNull() ?: return
        busy = true
        val id = "ann-${counter++}"
        val f = fileFor(id)
        val r = tts?.synthesizeToFile(text, Bundle(), f, id) ?: TextToSpeech.ERROR
        if (r != TextToSpeech.SUCCESS) { busy = false; Log.w(TAG, "synthesizeToFile gagal ($r)") }
    }

    private fun fileFor(id: String) = File(appContext.cacheDir, "$id.wav")

    private fun playFile(id: String?) {
        id ?: return finishCurrent(null)
        val f = fileFor(id)
        if (!f.exists() || f.length() < 100) { finishCurrent(id); return }
        try {
            val mp = MediaPlayer()
            player = mp
            mp.setAudioAttributes(attrs())
            mp.setDataSource(f.absolutePath)
            mp.prepare()
            try { mp.preferredDevice = AudioRouting.musicOutputDevice() } catch (_: RuntimeException) { }
            mp.setOnCompletionListener { finishCurrent(id) }
            mp.setOnErrorListener { _, _, _ -> finishCurrent(id); true }
            mp.start()
        } catch (e: Exception) {
            Log.w(TAG, "gagal memutar pengumuman: $e")
            finishCurrent(id)
        }
    }

    private fun finishCurrent(id: String?) {
        try { player?.release() } catch (_: RuntimeException) { }
        player = null
        if (id != null) fileFor(id).delete()
        busy = false
        pump()
    }

    /** Hentikan dan kosongkan antrean (interkom dimatikan). */
    fun clear() {
        main.post {
            queue.clear()
            try { player?.stop() } catch (_: RuntimeException) { }
            finishCurrent(null)
        }
    }
}
