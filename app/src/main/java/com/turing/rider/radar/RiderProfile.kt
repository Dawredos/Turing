package com.turing.rider.radar

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import com.turing.rider.voice.AudioQualityMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.SecureRandom
import java.util.UUID

/**
 * Profil & pengaturan rombongan milik pengguna, satu sumber kebenaran untuk Radar dan Interkom:
 * nama tampilan (mis. "Budi - Vario"), warna marker, kode rombongan, dan pilihan Interkom Internet.
 *
 * Panggil [init] sekali (TuringApp, dan aman dipanggil ulang). Perubahan lewat [setProfile] / [setRoom]
 * langsung tersimpan dan diumumkan lewat StateFlow.
 */
object RiderProfile {

    private const val PREFS = "myturing_radar"
    private const val KEY_RIDER_ID = "rider_id"
    private const val KEY_NAME = "display_name"
    private const val KEY_COLOR = "marker_color"
    private const val KEY_ROOM = "room_code"
    private const val KEY_INTERNET_INTERCOM = "internet_intercom"
    private const val KEY_HOTSPOT_INTERCOM = "hotspot_intercom"
    private const val KEY_AUDIO_MODE = "audio_quality_mode"
    private const val SHORT_PREFIX = "TUR"
    private const val SHORT_LEN = 5
    private const val MAX_NAME = 24
    private const val ROOM_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789" // tanpa 0/O dan 1/I

    private var prefs: SharedPreferences? = null

    /** ID tetap perangkat ini (dipakai sebagai kunci node di Firebase). */
    @Volatile var riderId: String = ""
        private set

    private val _name = MutableStateFlow("")
    val name: StateFlow<String> = _name.asStateFlow()

    private val _color = MutableStateFlow(RadarPalette.COLORS[0])
    val color: StateFlow<Int> = _color.asStateFlow()

    private val _room = MutableStateFlow("")
    val room: StateFlow<String> = _room.asStateFlow()

    private val _internetIntercom = MutableStateFlow(false)
    val internetIntercom: StateFlow<Boolean> = _internetIntercom.asStateFlow()

    private val _hotspotIntercom = MutableStateFlow(false)
    /** Mode Interkom Hotspot (LAN Only). Bila Internet juga true, Internet yang menang (perilaku lama tidak berubah). */
    val hotspotIntercom: StateFlow<Boolean> = _hotspotIntercom.asStateFlow()

    private val _audioMode = MutableStateFlow(AudioQualityMode.DEFAULT)
    val audioMode: StateFlow<AudioQualityMode> = _audioMode.asStateFlow()

    @Synchronized
    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p

        riderId = p.getString(KEY_RIDER_ID, null)
            ?: UUID.randomUUID().toString().replace("-", "").take(10)
                .also { p.edit().putString(KEY_RIDER_ID, it).apply() }

        _name.value = p.getString(KEY_NAME, null)?.let { sanitizeName(it) }
            ?: sanitizeName(Build.MODEL.orEmpty()) ?: "Rider"

        _color.value = if (p.contains(KEY_COLOR)) p.getInt(KEY_COLOR, RadarPalette.COLORS[0])
        else RadarPalette.forId(riderId)

        _room.value = p.getString(KEY_ROOM, null)?.let { normalizeRoom(it) }
            ?: randomRoom().also { p.edit().putString(KEY_ROOM, it).apply() }

        _internetIntercom.value = p.getBoolean(KEY_INTERNET_INTERCOM, false)
        _hotspotIntercom.value = p.getBoolean(KEY_HOTSPOT_INTERCOM, false)
        _audioMode.value = AudioQualityMode.fromKey(p.getString(KEY_AUDIO_MODE, null))
    }

    /** Pulihkan identitas dari cadangan cloud (pindah HP). Aplikasi harus dimulai ulang sesudahnya. */
    @Synchronized
    fun restoreIdentity(id: String, rawName: String, colorArgb: Int, rawRoom: String) {
        if (id.isBlank()) return
        val e = prefs?.edit() ?: return
        e.putString(KEY_RIDER_ID, id)
        sanitizeName(rawName)?.let { e.putString(KEY_NAME, it) }
        e.putInt(KEY_COLOR, colorArgb)
        normalizeRoom(rawRoom)?.let { e.putString(KEY_ROOM, it) }
        e.commit()
    }

    /** Identitas baru (riderId baru) tanpa menghapus data lokal; dipakai saat akun cloud berganti tanpa cadangan. */
    @Synchronized
    fun regenerateId() {
        prefs?.edit()?.putString(KEY_RIDER_ID, UUID.randomUUID().toString().replace("-", "").take(10))?.commit()
    }

    /** @return false jika [rawName] kosong setelah dibersihkan. */
    fun setProfile(rawName: String, colorArgb: Int): Boolean {
        val name = sanitizeName(rawName) ?: return false
        prefs?.edit()?.putString(KEY_NAME, name)?.putInt(KEY_COLOR, colorArgb)?.apply()
        _name.value = name
        _color.value = colorArgb
        return true
    }

    /** @return false jika kode tidak valid (harus 6-20 huruf/angka). */
    fun setRoom(raw: String): Boolean {
        val code = normalizeRoom(raw) ?: return false
        prefs?.edit()?.putString(KEY_ROOM, code)?.apply()
        _room.value = code
        return true
    }

    fun setInternetIntercom(on: Boolean) {
        prefs?.edit()?.putBoolean(KEY_INTERNET_INTERCOM, on)?.apply()
        _internetIntercom.value = on
    }

    fun setHotspotIntercom(on: Boolean) {
        prefs?.edit()?.putBoolean(KEY_HOTSPOT_INTERCOM, on)?.apply()
        _hotspotIntercom.value = on
    }

    fun setAudioMode(mode: AudioQualityMode) {
        prefs?.edit()?.putString(KEY_AUDIO_MODE, mode.key)?.apply()
        _audioMode.value = mode
    }

    /** Kode pendek untuk Interkom Internet, mis. `TUR-K7M2Q` (tersimpan sebagai `TURK7M2Q`). */
    fun shortRoomCode(): String {
        val rnd = SecureRandom()
        return SHORT_PREFIX + buildString { repeat(SHORT_LEN) { append(ROOM_ALPHABET[rnd.nextInt(ROOM_ALPHABET.length)]) } }
    }

    /** Tampilan kode: kode pendek diberi tanda hubung (`TUR-K7M2Q`), kode lain apa adanya. */
    fun formatRoom(code: String): String =
        if (code.length == SHORT_PREFIX.length + SHORT_LEN && code.startsWith(SHORT_PREFIX))
            SHORT_PREFIX + "-" + code.substring(SHORT_PREFIX.length)
        else code

    fun randomRoom(): String {
        val rnd = SecureRandom()
        return buildString { repeat(10) { append(ROOM_ALPHABET[rnd.nextInt(ROOM_ALPHABET.length)]) } }
    }

    /** Rapikan nama: buang karakter kontrol & spasi ganda, maksimal [MAX_NAME] karakter. Null jika kosong. */
    fun sanitizeName(raw: String): String? {
        val cleaned = raw.filter { !it.isISOControl() }
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(MAX_NAME)
            .trim()
        return cleaned.ifEmpty { null }
    }

    private fun normalizeRoom(raw: String): String? {
        val code = raw.uppercase().filter { it in 'A'..'Z' || it in '0'..'9' }
        return if (code.length in 6..20) code else null
    }
}
