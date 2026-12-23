import com.turing.rider.hotspot.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.exitProcess

/** Tes fungsional protokol Hotspot di JVM (loopback). Bukan pengganti uji di perangkat Android. */
private var passed = 0
private var failed = 0
private fun check(name: String, ok: Boolean, extra: String = "") {
    if (ok) { passed++; println("PASS  $name") } else { failed++; println("FAIL  $name $extra") }
}
private fun waitFor(ms: Long = 5000, cond: () -> Boolean): Boolean {
    val end = System.currentTimeMillis() + ms
    while (System.currentTimeMillis() < end) { if (cond()) return true; Thread.sleep(20) }
    return cond()
}

class Rec : HotspotClient.Listener {
    @Volatile var state = HotspotClient.State.IDLE
    @Volatile var detail: String? = null
    @Volatile var roster: List<HsPeer> = emptyList()
    val audio = CopyOnWriteArrayList<Pair<String, ByteArray>>()
    val loc = CopyOnWriteArrayList<Pair<String, ByteArray>>()
    val chat = CopyOnWriteArrayList<Pair<String, String>>()
    val music = CopyOnWriteArrayList<Pair<String, ByteArray>>()
    val states = CopyOnWriteArrayList<HotspotClient.State>()
    val status = CopyOnWriteArrayList<Triple<String, Int, Boolean>>()
    @Volatile var peerRtts: Map<String, Int> = emptyMap()
    override fun onStatus(srcId: String, batteryPct: Int, charging: Boolean) { status += Triple(srcId, batteryPct, charging) }
    override fun onPeerRtts(rtts: Map<String, Int>) { peerRtts = rtts }
    override fun onState(state: HotspotClient.State, detail: String?) { this.state = state; this.detail = detail; states += state }
    override fun onRoster(peers: List<HsPeer>) { roster = peers }
    override fun onAudio(srcId: String, pcm: ByteArray) { audio += srcId to pcm }
    override fun onLocation(srcId: String, data: ByteArray) { loc += srcId to data }
    override fun onChat(srcId: String, data: ByteArray) { chat += srcId to String(data) }
    override fun onMusic(srcId: String, data: ByteArray) { music += srcId to data }
}

class HostRec : HotspotServer.Listener {
    @Volatile var clients: List<HsPeer> = emptyList()
    val status = CopyOnWriteArrayList<Triple<String, Int, Boolean>>()
    @Volatile var rtts: Map<String, Int> = emptyMap()
    override fun onStatus(srcId: String, batteryPct: Int, charging: Boolean) { status += Triple(srcId, batteryPct, charging) }
    override fun onRtts(rtts: Map<String, Int>) { this.rtts = rtts }
    val audio = CopyOnWriteArrayList<Pair<String, ByteArray>>()
    val chat = CopyOnWriteArrayList<Pair<String, String>>()
    val music = CopyOnWriteArrayList<Pair<String, ByteArray>>()
    val loc = CopyOnWriteArrayList<Pair<String, ByteArray>>()
    override fun onClientsChanged(clients: List<HsPeer>) { this.clients = clients }
    override fun onAudio(srcId: String, pcm: ByteArray) { audio += srcId to pcm }
    override fun onLocation(srcId: String, data: ByteArray) { loc += srcId to data }
    override fun onChat(srcId: String, data: ByteArray) { chat += srcId to String(data) }
    override fun onMusic(srcId: String, data: ByteArray) { music += srcId to data }
}

fun pairing(port: Int, token: String, room: String = "TURABCDE") =
    HsPairing("DIRECT-xx-Test", "pw12345678", "wpa2", room, "127.0.0.1", port, token, System.currentTimeMillis() + 60_000, "Host")

fun main() {
    // ---------- 0. pairing QR round trip
    val pp = HsPairing("DIRECT-ab-Tür & Co|x", "p@ss w=rd&?", "wpa2", "TURK7M2Q", "192.168.43.1", 41234, "tok_-abc", 1234567890123L, "Budi | Vario")
    check("QR encode/parse round trip (karakter khusus)", HsPairing.parse(pp.encode()) == pp)
    check("QR bukan Turing ditolak", HsPairing.parse("https://example.com") == null && HsPairing.parse("WIFI:T:WPA;S:x;P:y;;") == null)
    check("QR rusak ditolak", HsPairing.parse("turinghs://join?v=1&ssid=a") == null && HsPairing.parse("turinghs://join?v=9&ssid=a&room=r&port=1&tok=t") == null)

    // ---------- 1. auth
    val hr = HostRec()
    val server = HotspotServer("TURABCDE", "HOSTID0001", "Host Rider", hr, maxClients = 3, tokenTtlMs = 60_000)
    val port = server.start()
    val tok = server.currentToken()

    val bad = Rec(); val cBad = HotspotClient("BAD0000001", "Bad", bad)
    cBad.start(pairing(port, "salahsalahsalah"), { "127.0.0.1" })
    check("token salah ditolak (FAILED/token)", waitFor { bad.state == HotspotClient.State.FAILED } && bad.detail == "token", "state=${bad.state} ${bad.detail}")
    cBad.stop()

    val wr = Rec(); val cWr = HotspotClient("WRM0000001", "WrongRoom", wr)
    cWr.start(pairing(port, tok, room = "TURZZZZZ"), { "127.0.0.1" })
    check("room ID salah ditolak", waitFor { wr.state == HotspotClient.State.FAILED } && wr.detail == "room", "state=${wr.state} ${wr.detail}")
    cWr.stop()

    val ra = Rec(); val ca = HotspotClient("RIDERA0001", "Alice", ra); ca.start(pairing(port, tok), { "127.0.0.1" })
    val rb = Rec(); val cb = HotspotClient("RIDERB0001", "Bob", rb); cb.start(pairing(port, tok), { "127.0.0.1" })
    check("2 klien login dengan token benar", waitFor { ra.state == HotspotClient.State.CONNECTED && rb.state == HotspotClient.State.CONNECTED })
    check("host melihat 2 klien", waitFor { hr.clients.size == 2 })
    check("roster klien A = host + B", waitFor { ra.roster.map { it.id }.toSet() == setOf("HOSTID0001", "RIDERB0001") }, ra.roster.toString())
    check("roster klien B = host + A", waitFor { rb.roster.map { it.id }.toSet() == setOf("HOSTID0001", "RIDERA0001") })

    // ---------- 2. relay audio
    val frame = ByteArray(640) { (it % 100).toByte() }
    ca.sendAudio(frame)
    check("audio A -> B lewat relay Host", waitFor { rb.audio.any { it.first == "RIDERA0001" && it.second.contentEquals(frame) } })
    check("audio A -> Host (host ikut mendengar)", waitFor { hr.audio.any { it.first == "RIDERA0001" } })
    Thread.sleep(200)
    check("audio A TIDAK kembali ke A (tanpa gema)", ra.audio.isEmpty())
    server.sendAudio(frame)
    check("audio Host -> A dan B", waitFor { ra.audio.any { it.first == "HOSTID0001" } && rb.audio.any { it.first == "HOSTID0001" } })

    // ---------- 3. lokasi, chat, musik (routing per tujuan)
    ca.sendLocation(byteArrayOf(1, 2, 3))
    check("lokasi A -> B & Host", waitFor { rb.loc.any { it.first == "RIDERA0001" } && hr.loc.any { it.first == "RIDERA0001" } })
    check("chat A -> B (routing via Host)", ca.sendChat("RIDERB0001", "halo B".toByteArray()) && waitFor { rb.chat.any { it.first == "RIDERA0001" && it.second == "halo B" } })
    check("chat A -> Host", ca.sendChat("HOSTID0001", "halo host".toByteArray()) && waitFor { hr.chat.any { it.first == "RIDERA0001" && it.second == "halo host" } })
    check("chat Host -> A", server.sendChat("RIDERA0001", "balas".toByteArray()) && waitFor { ra.chat.any { it.second == "balas" } })
    check("chat ke tujuan tak dikenal = false", !ca.sendChat("NOBODY0001", "x".toByteArray()) && !server.sendChat("NOBODY0001", "x".toByteArray()))
    check("chat tidak bocor ke pihak ketiga", rb.chat.none { it.second == "halo host" } && ra.chat.none { it.second == "halo B" })
    val chunk = ByteArray(15_000) { (it * 7).toByte() }
    check("musik A -> B (15 KB, routing)", ca.sendMusic("RIDERB0001", chunk) && waitFor { rb.music.any { it.first == "RIDERA0001" && it.second.contentEquals(chunk) } })
    check("musik Host -> B", server.sendMusic("RIDERB0001", chunk) && waitFor { rb.music.count { it.first == "HOSTID0001" } == 1 })
    check("musikBacklog kembali 0 setelah terkirim", waitFor { server.musicBacklog("RIDERB0001") == 0L && ca.musicBacklog() == 0L })

    // ---------- 3b. kualitas koneksi (RTT) dan status baterai
    check("Host mengukur RTT tiap klien (<=5 dtk)", waitFor(6000) { hr.rtts.keys.containsAll(setOf("RIDERA0001", "RIDERB0001")) }, hr.rtts.toString())
    check("RTT loopback wajar (0..200 ms)", hr.rtts.values.all { it in 0..200 }, hr.rtts.toString())
    check("klien A menerima tabel RTT Host untuk B", waitFor(6000) { ra.peerRtts.containsKey("RIDERB0001") }, ra.peerRtts.toString())
    check("klien A punya RTT sendiri ke Host", waitFor(6000) { ca.rttMs >= 0 }, "rtt=${ca.rttMs}")
    ca.sendStatus(18, false)
    check("baterai A -> B & Host (di-relay)", waitFor { rb.status.any { it == Triple("RIDERA0001", 18, false) } && hr.status.any { it == Triple("RIDERA0001", 18, false) } })
    server.sendStatus(77, true)
    check("baterai Host -> A dan B", waitFor { ra.status.any { it == Triple("HOSTID0001", 77, true) } && rb.status.any { it == Triple("HOSTID0001", 77, true) } })
    Thread.sleep(300)
    check("baterai A tidak kembali ke A", ra.status.none { it.first == "RIDERA0001" })
    check("status baterai nilai di luar rentang dijepit 0..100", run { ca.sendStatus(250, false); waitFor { hr.status.any { it.first == "RIDERA0001" && it.second == 100 } } })

    // ---------- 4. reconnect NYATA: proxy TCP yang diputus paksa (mensimulasikan Wi-Fi putus)
    val proxy = CutProxy(port)
    val rp = Rec(); val cp = HotspotClient("RIDERP0001", "Pat", rp)
    cp.start(pairing(proxy.port, tok).copy(host = "127.0.0.1"), { "127.0.0.1" })
    check("klien via proxy tersambung", waitFor { rp.state == HotspotClient.State.CONNECTED })
    check("roster Host melihat Pat", waitFor { hr.clients.any { it.id == "RIDERP0001" } })
    server.refreshToken() // token QR lama TIDAK berlaku lagi: reconnect wajib memakai resumeKey
    val connectedBefore = rp.states.count { it == HotspotClient.State.CONNECTED }
    proxy.cutAll()
    check("klien mendeteksi putus (RECONNECTING)", waitFor { rp.states.contains(HotspotClient.State.RECONNECTING) })
    check("klien tersambung ulang otomatis dengan resumeKey", waitFor(10_000) { rp.states.count { it == HotspotClient.State.CONNECTED } > connectedBefore && rp.state == HotspotClient.State.CONNECTED }, "states=${rp.states}")
    check("Host tetap memiliki tepat 1 entri Pat setelah reconnect", waitFor { hr.clients.count { it.id == "RIDERP0001" } == 1 })
    rb.audio.clear()
    cp.sendAudio(frame)
    check("audio mengalir lagi setelah reconnect (Pat -> B)", waitFor { rb.audio.any { it.first == "RIDERP0001" } })
    // putus berulang 3x berturut-turut
    var okRepeat = true
    repeat(3) {
        val n = rp.states.count { it == HotspotClient.State.CONNECTED }
        proxy.cutAll()
        okRepeat = okRepeat && waitFor(10_000) { rp.states.count { s -> s == HotspotClient.State.CONNECTED } > n }
    }
    check("reconnect berulang 3x tetap berhasil", okRepeat)
    // pemulihan setelah rider lain ikut putus/masuk: roster Pat ke B tetap benar
    check("roster B masih memuat Pat setelah reconnect berulang", waitFor { rb.roster.any { it.id == "RIDERP0001" } })
    // duplikat riderId: koneksi baru MENGGANTI yang lama, Host tidak punya entri ganda
    val rd = Rec(); val cd = HotspotClient("RIDERB0001", "Bob-dup", rd); cd.start(pairing(port, server.currentToken()), { "127.0.0.1" })
    check("rider dengan ID sama menggantikan koneksi lama (tanpa entri ganda)", waitFor { rd.state == HotspotClient.State.CONNECTED } && waitFor { hr.clients.count { it.id == "RIDERB0001" } == 1 })
    cd.stop()
    cp.stop(); proxy.close()
    check("Host menghapus rider yang stop", waitFor { hr.clients.none { it.id == "RIDERP0001" } })

    // ---------- 5. batas pengaman klien (maxClients=3). Saat ini terhubung: A, B (+ mungkin Bob-dup pergi)
    waitFor { server.clientCount() <= 2 }
    server.refreshToken()
    val extras = (1..4).map { i -> Rec().also { r -> HotspotClient("EXTRA0000$i", "E$i", r).also { c -> c.start(pairing(port, server.currentToken()), { "127.0.0.1" }) } } }
    Thread.sleep(2000)
    check("klien melewati batas pengaman ditolak 'full' dan jumlah tidak melebihi maxClients",
        server.clientCount() <= 3 && extras.any { it.detail == "full" }, "count=${server.clientCount()} details=${extras.map { it.detail }}")

    // ---------- 6. stop bersih
    ca.stop(); cb.stop()
    server.stop()
    check("server stop: tidak ada klien tersisa", server.clientCount() == 0)

    println("\nHASIL: $passed lulus, $failed gagal")
    exitProcess(if (failed == 0) 0 else 1)
}

/** Proxy TCP satu arah-ke-server yang bisa memutus semua koneksi sekaligus. */
class CutProxy(private val target: Int) {
    private val ss = java.net.ServerSocket(0)
    val port get() = ss.localPort
    private val socks = CopyOnWriteArrayList<java.net.Socket>()
    init {
        Thread {
            while (!ss.isClosed) {
                val c = try { ss.accept() } catch (_: Exception) { break }
                val t = try { java.net.Socket("127.0.0.1", target) } catch (_: Exception) { c.close(); continue }
                socks += c; socks += t
                pump(c, t); pump(t, c)
            }
        }.also { it.isDaemon = true }.start()
    }
    private fun pump(a: java.net.Socket, b: java.net.Socket) = Thread {
        try { val i = a.getInputStream(); val o = b.getOutputStream(); val buf = ByteArray(8192)
            while (true) { val n = i.read(buf); if (n < 0) break; o.write(buf, 0, n) } } catch (_: Exception) { }
        try { a.close() } catch (_: Exception) { }; try { b.close() } catch (_: Exception) { }
    }.also { it.isDaemon = true }.start()
    fun cutAll() { socks.forEach { try { it.close() } catch (_: Exception) { } }; socks.clear() }
    fun close() { cutAll(); ss.close() }
}
