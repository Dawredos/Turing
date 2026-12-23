package com.turing.rider.hotspot

import java.io.DataInputStream
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.withLock

/*
 * Protokol Interkom Hotspot (LAN Only). Murni Kotlin/JVM (tanpa Android) supaya bisa diuji beban di JVM.
 *
 * Topologi BINTANG: Host menjalankan server TCP di jaringan hotspot-nya, semua klien menyambung ke Host.
 * Host me-relay audio/lokasi/chat/musik. Tiap klien hanya memegang SATU koneksi (bukan mesh), sehingga beban
 * CPU/bandwidth/memori per klien tetap konstan berapa pun jumlah rider.
 *
 * Bingkai di kabel: [panjang:4 BE][jenis:1][isi]  (panjang = 1 + isi).
 */

/** Rider di dalam room Hotspot. [id] = riderId permanen. */
data class HsPeer(val id: String, val name: String)

internal object HsProto {
    const val VERSION = 1

    const val T_CHALLENGE: Byte = 1   // s->c: [nonce:16][str room][u8 versi]
    const val T_AUTH: Byte = 2        // c->s: [u8 mode][str riderId][str nama][mac:32]
    const val T_AUTH_OK: Byte = 3     // s->c: [str hostId][str hostNama][str resumeKey]
    const val T_AUTH_FAIL: Byte = 4   // s->c: [str alasan]
    const val T_ROSTER: Byte = 5      // s->c: [u16 jumlah]{[str id][str nama]}
    const val T_PING: Byte = 6        // dua arah: [i64 waktu]
    const val T_PONG: Byte = 7        // dua arah: [i64 waktu] (gema)
    const val T_AUDIO: Byte = 10      // c->s: [pcm]            s->c: [str asal][pcm]
    const val T_LOCATION: Byte = 11   // c->s: [data]           s->c: [str asal][data]
    const val T_CHAT: Byte = 12       // c->s: [str tujuan][data]  s->c: [str asal][data]
    const val T_MUSIC: Byte = 13      // c->s: [str tujuan][data]  s->c: [str asal][data]
    const val T_QUALITY: Byte = 14    // s->c: [u16 jumlah]{[str id][u16 rttMs; 0xFFFF = belum terukur]} RTT Host<->tiap klien
    const val T_STATUS: Byte = 15     // c->s: [u8 baterai%][u8 mengisi]   s->c: [str asal][u8 baterai%][u8 mengisi]

    const val MODE_TOKEN = 0
    const val MODE_RESUME = 1

    const val FAIL_TOKEN = "token"
    const val FAIL_FULL = "full"
    const val FAIL_ROOM = "room"
    const val FAIL_RATE = "rate"
    const val FAIL_PROTO = "proto"

    const val MAX_FRAME = 256 * 1024
    const val PING_EVERY_MS = 2_000L
    const val DEAD_AFTER_MS = 7_000L
    const val AUTH_TIMEOUT_MS = 5_000

    private val rnd = SecureRandom()
    fun randomBytes(n: Int) = ByteArray(n).also { rnd.nextBytes(it) }

    /** Token pairing / resume key: 128 bit acak, base64url tanpa padding. */
    fun newSecret(): String =
        java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes(16))

    fun mac(secret: String, nonce: ByteArray, riderId: String, room: String): ByteArray {
        val m = Mac.getInstance("HmacSHA256")
        m.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        m.update(nonce)
        m.update(riderId.toByteArray(Charsets.UTF_8))
        m.update(0)
        m.update(room.toByteArray(Charsets.UTF_8))
        return m.doFinal()
    }

    fun constEq(a: ByteArray, b: ByteArray) = MessageDigest.isEqual(a, b)

    fun u8(v: Int) = byteArrayOf(v.toByte())

    fun i64(v: Long): ByteArray = ByteArray(8) { i -> (v shr (56 - 8 * i)).toByte() }

    fun str(s: String): ByteArray {
        val b = s.toByteArray(Charsets.UTF_8)
        require(b.size <= 0xFFFF) { "string terlalu panjang" }
        val o = ByteArray(2 + b.size)
        o[0] = (b.size shr 8).toByte(); o[1] = b.size.toByte()
        System.arraycopy(b, 0, o, 2, b.size)
        return o
    }

    fun frame(type: Byte, vararg parts: ByteArray): ByteArray {
        var n = 1
        for (p in parts) n += p.size
        val o = ByteArray(4 + n)
        o[0] = (n ushr 24).toByte(); o[1] = (n ushr 16).toByte(); o[2] = (n ushr 8).toByte(); o[3] = n.toByte()
        o[4] = type
        var off = 5
        for (p in parts) { System.arraycopy(p, 0, o, off, p.size); off += p.size }
        return o
    }

    class Frame(val type: Byte, val body: ByteArray)

    /** @throws java.io.IOException jika koneksi putus atau bingkai tidak sah. */
    fun readFrame(din: DataInputStream): Frame {
        val n = din.readInt()
        if (n < 1 || n > MAX_FRAME) throw java.io.IOException("bingkai tidak sah ($n)")
        val type = din.readByte()
        val body = ByteArray(n - 1)
        din.readFully(body)
        return Frame(type, body)
    }

    fun roster(peers: List<HsPeer>): ByteArray {
        val parts = ArrayList<ByteArray>(peers.size * 2 + 1)
        parts += byteArrayOf((peers.size shr 8).toByte(), peers.size.toByte())
        peers.forEach { parts += str(it.id); parts += str(it.name) }
        return frame(T_ROSTER, *parts.toTypedArray())
    }

    fun parseRoster(body: ByteArray): List<HsPeer> {
        val r = Rd(body)
        val n = (r.u8() shl 8) or r.u8()
        return List(n) { HsPeer(r.str(), r.str()) }
    }
}

/** Pembaca biner sederhana. Melempar IllegalArgumentException/IndexOutOfBounds bila isi rusak. */
internal class Rd(private val b: ByteArray, private var p: Int = 0) {
    fun u8(): Int { require(p < b.size); return b[p++].toInt() and 0xFF }
    fun str(): String {
        val n = (u8() shl 8) or u8()
        require(p + n <= b.size)
        return String(b, p, n, Charsets.UTF_8).also { p += n }
    }
    fun bytes(n: Int): ByteArray { require(n >= 0 && p + n <= b.size); return b.copyOfRange(p, p + n).also { p += n } }
    fun rest(): ByteArray = b.copyOfRange(p, b.size).also { p = b.size }
    fun i64(): Long { var v = 0L; repeat(8) { v = (v shl 8) or u8().toLong() }; return v }
}

/**
 * Antrean kirim satu koneksi, tiga jalur berprioritas:
 *  urgent (ping/pong) > audio (maks [maxAudio] frame, membuang yang TERTUA agar delay tidak menumpuk) > kontrol
 *  (chat/musik/roster; batas [maxControlBytes], tidak pernah membuang diam-diam: penuh = penolakan).
 */
internal class Outbox(private val maxAudio: Int = 8, private val maxControlBytes: Long = 16L * 1024 * 1024) {
    private class Ctl(val bytes: ByteArray, val music: Boolean)

    private val lock = ReentrantLock()
    private val cond = lock.newCondition()
    private val urgent = ArrayDeque<ByteArray>()
    private val audio = ArrayDeque<ByteArray>()
    private val control = ArrayDeque<Ctl>()
    private var controlBytes = 0L
    private var musicBytesQ = 0L
    private var closed = false

    val droppedAudio = AtomicLong()

    val musicBytes: Long get() = lock.withLock { musicBytesQ }

    fun putUrgent(f: ByteArray) = lock.withLock { if (!closed) { urgent.addLast(f); cond.signal() } }

    fun putAudio(f: ByteArray) = lock.withLock {
        if (closed) return@withLock
        audio.addLast(f)
        while (audio.size > maxAudio) { audio.removeFirst(); droppedAudio.incrementAndGet() }
        cond.signal()
    }

    /** @return false jika antrean penuh / ditutup (pemanggil menganggap rider itu tidak terjangkau). */
    fun putControl(f: ByteArray, music: Boolean = false): Boolean = lock.withLock {
        if (closed || controlBytes + f.size > maxControlBytes) return@withLock false
        control.addLast(Ctl(f, music))
        controlBytes += f.size
        if (music) musicBytesQ += f.size
        cond.signal()
        true
    }

    /** Blokir sampai ada bingkai; null jika ditutup. */
    fun take(): ByteArray? = lock.withLock {
        while (true) {
            if (closed) return@withLock null
            urgent.removeFirstOrNull()?.let { return@withLock it }
            audio.removeFirstOrNull()?.let { return@withLock it }
            control.removeFirstOrNull()?.let {
                controlBytes -= it.bytes.size
                if (it.music) musicBytesQ -= it.bytes.size
                return@withLock it.bytes
            }
            cond.await()
        }
        @Suppress("UNREACHABLE_CODE") null
    }

    fun close() = lock.withLock { closed = true; urgent.clear(); audio.clear(); control.clear(); cond.signalAll() }
}

/**
 * Data pairing yang dibawa QR: jaringan (SSID/sandi), Room ID, endpoint (host:port), token sementara.
 * Format teks: `turinghs://join?v=1&ssid=..&pw=..&sec=wpa2&room=..&host=..&port=..&tok=..&exp=..&hn=..`
 */
data class HsPairing(
    val ssid: String,
    val password: String,
    val security: String,      // "wpa2" | "wpa3" | "open"
    val room: String,
    val host: String,          // IP host di jaringan hotspot (bisa kosong: klien memakai gateway)
    val port: Int,
    val token: String,
    val expiresAtMs: Long,
    val hostName: String = ""
) {
    fun encode(): String = buildString {
        append(SCHEME)
        fun kv(k: String, v: String) { append('&').append(k).append('=').append(URLEncoder.encode(v, "UTF-8")) }
        append("v=").append(HsProto.VERSION)
        kv("ssid", ssid); kv("pw", password); kv("sec", security); kv("room", room)
        kv("host", host); kv("port", port.toString()); kv("tok", token); kv("exp", expiresAtMs.toString()); kv("hn", hostName)
    }

    companion object {
        const val SCHEME = "turinghs://join?"

        /** @return null jika bukan QR Hotspot Turing atau datanya tidak lengkap/rusak. */
        fun parse(raw: String): HsPairing? {
            val s = raw.trim()
            if (!s.startsWith(SCHEME)) return null
            return try {
                val m = HashMap<String, String>()
                s.substring(SCHEME.length).split('&').forEach {
                    val i = it.indexOf('=')
                    if (i > 0) m[it.substring(0, i)] = URLDecoder.decode(it.substring(i + 1), "UTF-8")
                }
                if ((m["v"] ?: return null).toIntOrNull() != HsProto.VERSION) return null
                val port = m["port"]?.toIntOrNull() ?: return null
                if (port !in 1..65535) return null
                val p = HsPairing(
                    ssid = m["ssid"].orEmpty(), password = m["pw"].orEmpty(), security = m["sec"] ?: "wpa2",
                    room = m["room"].orEmpty(), host = m["host"].orEmpty(), port = port,
                    token = m["tok"].orEmpty(), expiresAtMs = m["exp"]?.toLongOrNull() ?: 0L, hostName = m["hn"].orEmpty()
                )
                if (p.ssid.isBlank() || p.room.isBlank() || p.token.isBlank()) null else p
            } catch (_: Exception) { null }
        }
    }
}
