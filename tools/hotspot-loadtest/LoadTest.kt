import com.turing.rider.hotspot.*
import java.lang.management.ManagementFactory
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.system.exitProcess

/**
 * Uji beban protokol Hotspot (JVM, loopback). Dua proses agar CPU/memori Host terukur sendiri:
 *   java LoadTestKt host                      -> mencetak "READY <port> <token>", berhenti saat stdin ditutup, lalu mencetak statistik Host
 *   java LoadTestKt clients <port> <token> <N> <speakers> <detik> [musik]
 * Pembicara mengirim frame PCM 640 byte tiap 20 ms (sama persis dengan AudioEngine). Tiap frame membawa nomor urut + waktu kirim.
 * Latensi = waktu dari pembicara -> Host -> penerima (satu arah, jam sama). TIDAK mencakup radio Wi-Fi, mikrofon, jitter buffer.
 */
private fun cpuMs(): Long = (ManagementFactory.getOperatingSystemMXBean() as com.sun.management.OperatingSystemMXBean).processCpuTime / 1_000_000

fun main(args: Array<String>) {
    when (args.getOrNull(0)) {
        "host" -> host(args.getOrNull(1)?.toIntOrNull() ?: 256)
        "clients" -> clients(args)
        else -> { println("pakai: host | clients <port> <token> <N> <speakers> <detik> [musik]"); exitProcess(2) }
    }
}

private fun host(maxClients: Int) {
    val l = object : HotspotServer.Listener {
        override fun onClientsChanged(clients: List<HsPeer>) {}
        override fun onAudio(srcId: String, pcm: ByteArray) {}
        override fun onLocation(srcId: String, data: ByteArray) {}
        override fun onChat(srcId: String, data: ByteArray) {}
        override fun onMusic(srcId: String, data: ByteArray) {}
    }
    val s = HotspotServer("TURLOAD1", "HOSTLOAD01", "Host", l, maxClients = maxClients)
    val port = s.start()
    println("READY $port ${s.currentToken()}")
    System.out.flush()
    val c0 = cpuMs(); val t0 = System.nanoTime()
    var peakThreads = 0; var peakHeap = 0L
    val mon = Thread {
        while (true) {
            peakThreads = maxOf(peakThreads, Thread.activeCount())
            val rt = Runtime.getRuntime(); peakHeap = maxOf(peakHeap, rt.totalMemory() - rt.freeMemory())
            Thread.sleep(250)
        }
    }.also { it.isDaemon = true; it.start() }
    // tunggu sinyal berhenti dari stdin
    while (System.`in`.read() != -1) { }
    val wall = (System.nanoTime() - t0) / 1e6
    val cpu = cpuMs() - c0
    println("HOST cpu=${cpu}ms wall=${wall.toLong()}ms cpuAvg=${"%.1f".format(cpu / wall * 100)}%(dari 1 core) threadsPeak=$peakThreads heapPeak=${peakHeap / 1024 / 1024}MB droppedAudioAtServer=${s.droppedAudioFrames()}")
    s.stop()
}

private class Stat(val speakers: Int) {
    val received = AtomicLong()
    val lat = LongArray(2_000_000)
    val n = java.util.concurrent.atomic.AtomicInteger()
    fun add(us: Long) { val i = n.getAndIncrement(); if (i < lat.size) lat[i] = us }
}

private fun clients(a: Array<String>) {
    val port = a[1].toInt(); val tok = a[2]; val n = a[3].toInt(); val speakers = a[4].toInt(); val secs = a[5].toInt()
    val music = a.getOrNull(6) == "musik"
    val st = Stat(speakers)
    val musicRx = AtomicLong()
    val connected = java.util.concurrent.atomic.AtomicInteger()
    val list = ArrayList<HotspotClient>()
    val pair = HsPairing("x", "x", "wpa2", "TURLOAD1", "127.0.0.1", port, tok, Long.MAX_VALUE)
    for (i in 0 until n) {
        val id = "LOADC%05d".format(i)
        val c = HotspotClient(id, "R$i", object : HotspotClient.Listener {
            override fun onState(state: HotspotClient.State, detail: String?) { if (state == HotspotClient.State.CONNECTED) connected.incrementAndGet() }
            override fun onRoster(peers: List<HsPeer>) {}
            override fun onAudio(srcId: String, pcm: ByteArray) {
                val now = System.nanoTime()
                val sent = java.nio.ByteBuffer.wrap(pcm).getLong(4)
                st.received.incrementAndGet(); st.add((now - sent) / 1000)
            }
            override fun onLocation(srcId: String, data: ByteArray) {}
            override fun onChat(srcId: String, data: ByteArray) {}
            override fun onMusic(srcId: String, data: ByteArray) { musicRx.addAndGet(data.size.toLong()) }
        })
        c.start(pair, { "127.0.0.1" }); list += c
        if (i % 8 == 7) Thread.sleep(30)
    }
    val t = System.currentTimeMillis()
    while (connected.get() < n && System.currentTimeMillis() - t < 20_000) Thread.sleep(50)
    println("TERSAMBUNG ${connected.get()}/$n")
    if (connected.get() < n) { println("GAGAL: tidak semua klien tersambung"); exitProcess(3) }
    Thread.sleep(500)

    val c0 = cpuMs(); val t0 = System.nanoTime()
    val sent = AtomicLong()
    val stop = System.nanoTime() + secs * 1_000_000_000L
    val threads = (0 until speakers).map { sp ->
        Thread {
            val buf = ByteArray(640); var seq = 0
            var next = System.nanoTime() + sp * 3_000_000L
            while (System.nanoTime() < stop) {
                val bb = java.nio.ByteBuffer.wrap(buf); bb.putInt(0, seq++); bb.putLong(4, System.nanoTime())
                list[sp].sendAudio(buf.copyOf()); sent.incrementAndGet()
                next += 20_000_000L
                val d = next - System.nanoTime()
                if (d > 0) Thread.sleep(d / 1_000_000, (d % 1_000_000).toInt())
            }
        }.also { it.start() }
    }
    var musicSent = 0L
    val mt = if (music && n >= speakers + 2) Thread {
        val chunk = ByteArray(15_000); val dest = "LOADC%05d".format(speakers + 1); val src = list[speakers]
        while (System.nanoTime() < stop) {
            if (src.musicBacklog() < 120_000) { if (src.sendMusic(dest, chunk)) musicSent += chunk.size }
            Thread.sleep(30)
        }
    }.also { it.start() } else null
    threads.forEach { it.join() }; mt?.join()
    Thread.sleep(800) // biarkan frame terakhir tiba
    val wall = (System.nanoTime() - t0) / 1e6
    val cpu = cpuMs() - c0

    val expected = sent.get() * (n - 1)
    val got = st.received.get()
    val k = minOf(st.n.get(), st.lat.size)
    val arr = st.lat.copyOf(k).also { it.sort() }
    fun pct(p: Double) = if (k == 0) 0 else arr[minOf(k - 1, (k * p).toInt())] / 1000.0
    val mb = musicSent / 1e6
    println("N=$n speakers=$speakers ${secs}s${if (music) " +musik" else ""}")
    println("  frame dikirim=${sent.get()} diharapkan_terima=$expected diterima=$got hilang=${"%.3f".format((expected - got) * 100.0 / maxOf(1, expected))}%")
    println("  latensi relay (ms): p50=${"%.2f".format(pct(0.5))} p95=${"%.2f".format(pct(0.95))} p99=${"%.2f".format(pct(0.99))} max=${"%.2f".format(arr.lastOrNull()?.div(1000.0) ?: 0.0)}")
    println("  klien-proc cpu=${cpu}ms (${"%.1f".format(cpu / wall * 100)}% dari 1 core, mencakup SEMUA $n klien simulasi)")
    if (music) println("  musik dikirim=${"%.1f".format(mb)}MB diterima=${"%.1f".format(musicRx.get() / 1e6)}MB")
    val dropped = list.sumOf { it.droppedAudioFrames() }
    println("  frame audio dibuang antrean klien=$dropped reconnects=${list.sumOf { it.reconnects }}")
    list.forEach { it.stop() }
    exitProcess(0)
}
