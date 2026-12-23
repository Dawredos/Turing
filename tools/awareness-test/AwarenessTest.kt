import com.turing.rider.awareness.*
import kotlin.system.exitProcess

private var ok = 0; private var bad = 0
private fun check(n: String, c: Boolean, x: String = "") { if (c) { ok++; println("PASS  $n") } else { bad++; println("FAIL  $n $x") } }

fun main() {
    // ---- kualitas
    check("RTT 40ms = GOOD", PeerQuality.from(40).level == QualityLevel.GOOD)
    check("RTT 150ms = FAIR", PeerQuality.from(150).level == QualityLevel.FAIR)
    check("RTT 400ms = POOR", PeerQuality.from(400).level == QualityLevel.POOR)
    check("RTT 40ms tapi loss 10% = POOR", PeerQuality.from(40, 10f).level == QualityLevel.POOR)
    check("RTT null = UNKNOWN", PeerQuality.from(null).level == QualityLevel.UNKNOWN)

    // ---- join/leave
    val said = ArrayList<String>()
    val p = PresenceAnnouncer({ said += it })
    p.onPeers(mapOf("a" to "Budi"), 0); p.tick(1000)
    check("join belum diumumkan sebelum batch 1,5 dtk", said.isEmpty())
    p.tick(1600)
    check("join satu rider", said == listOf("Budi bergabung"), said.toString())
    said.clear()
    p.onPeers(mapOf("a" to "Budi", "b" to "Sari", "c" to "Andi"), 10_000); p.tick(11_600)
    check("2 join serentak digabung jadi satu kalimat", said == listOf("Sari dan Andi bergabung"), said.toString())
    said.clear()
    p.onPeers(mapOf("a" to "Budi", "b" to "Sari", "c" to "Andi", "d" to "X", "e" to "Y", "f" to "Z"), 20_000); p.tick(21_600)
    check("3+ join diringkas jumlahnya", said == listOf("3 rider bergabung"), said.toString())
    said.clear()
    p.onPeers(mapOf("b" to "Sari", "c" to "Andi", "d" to "X", "e" to "Y", "f" to "Z"), 30_000); p.tick(33_000)
    check("terputus belum diumumkan sebelum debounce 4 dtk", said.isEmpty())
    p.tick(34_100)
    check("terputus diumumkan setelah 4 dtk", said == listOf("Budi terputus"), said.toString())
    said.clear()
    p.onPeers(mapOf("c" to "Andi", "d" to "X", "e" to "Y", "f" to "Z"), 40_000)          // Sari putus
    p.onPeers(mapOf("b" to "Sari", "c" to "Andi", "d" to "X", "e" to "Y", "f" to "Z"), 41_500) // kembali < 4 dtk (BT berkedip)
    p.tick(50_000)
    check("rider yang berkedip (putus lalu kembali <4 dtk) tidak diumumkan sama sekali", said.isEmpty(), said.toString())
    p.onPeers(mapOf("b" to "Sari", "c" to "Andi", "d" to "X", "e" to "Y", "f" to "Z", "g" to "Q"), 60_000)
    p.onPeers(mapOf("b" to "Sari", "c" to "Andi", "d" to "X", "e" to "Y", "f" to "Z"), 60_500) // masuk lalu keluar sebelum diumumkan
    p.tick(70_000)
    check("rider masuk lalu keluar sebelum batch: tidak diumumkan", said.isEmpty(), said.toString())

    // ---- baterai
    val b = ArrayList<String>(); val bat = LowBatteryLogic({ b += it })
    bat.onStatus("a", "Budi", 50, false, false); check("baterai 50% diam", b.isEmpty())
    bat.onStatus("a", "Budi", 20, false, false); check("20% diumumkan", b == listOf("Baterai Budi tinggal 20 persen"), b.toString())
    bat.onStatus("a", "Budi", 19, false, false); check("19% tidak diulang (pita sama)", b.size == 1)
    bat.onStatus("a", "Budi", 10, false, false); check("10% diumumkan lagi", b.size == 2)
    bat.onStatus("a", "Budi", 5, false, false); check("5% diumumkan lagi", b.size == 3)
    bat.onStatus("a", "Budi", 4, false, false); check("4% tidak diulang", b.size == 3)
    bat.onStatus("a", "Budi", 30, false, false); bat.onStatus("a", "Budi", 18, false, false)
    check("setelah naik >25% diatur ulang, turun lagi diumumkan", b.size == 4)
    bat.onStatus("a", "Budi", 3, true, false); check("sedang diisi daya: tidak diumumkan", b.size == 4)
    bat.onStatus("self", "Saya", 15, false, true); check("baterai sendiri: kata 'Anda'", b.last() == "Baterai Anda tinggal 15 persen", b.last())

    // ---- jarak
    val d = ArrayList<String>(); val dm = DistanceMonitor({ d += it })
    val lat = -6.2; val lon = 106.8
    fun friend(metersNorth: Double, t: Long) = FriendPos("f", "Sari", lat + metersNorth / 111_320.0, lon, t)
    check("haversine 1000 m akurat (±5 m)", Math.abs(DistanceMonitor.distanceM(lat, lon, lat + 1000 / 111_320.0, lon) - 1000) < 5)
    check("format 480 m -> 500 meter", DistanceMonitor.formatDistance(480.0) == "500 meter")
    check("format 1234 m -> 1,2 kilometer", DistanceMonitor.formatDistance(1234.0) == "1,2 kilometer", DistanceMonitor.formatDistance(1234.0))
    var t = 0L
    dm.evaluate(lat, lon, listOf(friend(500.0, t)), 1000, t); check("dalam ambang: diam", d.isEmpty())
    t = 1000; dm.evaluate(lat, lon, listOf(friend(1500.0, t)), 1000, t)
    t = 5000; dm.evaluate(lat, lon, listOf(friend(1500.0, t)), 1000, t)
    check("melewati ambang <8 dtk: belum diumumkan (anti GPS loncat)", d.isEmpty())
    t = 9500; dm.evaluate(lat, lon, listOf(friend(1500.0, t)), 1000, t)
    check("melewati ambang 8+ dtk: diumumkan", d == listOf("Sari berjarak 1,5 kilometer"), d.toString())
    t = 20_000; dm.evaluate(lat, lon, listOf(friend(1600.0, t)), 1000, t)
    check("tidak diulang sebelum 90 dtk", d.size == 1)
    t = 100_000; dm.evaluate(lat, lon, listOf(friend(1600.0, t)), 1000, t)
    check("diulang setelah 90 dtk bila masih jauh", d.size == 2)
    t = 101_000; dm.evaluate(lat, lon, listOf(friend(900.0, t)), 1000, t)
    check("900 m (di antara 85% dan 100%): histeresis, belum 'dekat lagi'", d.size == 2)
    t = 102_000; dm.evaluate(lat, lon, listOf(friend(700.0, t)), 1000, t)
    check("700 m: 'sudah dekat lagi'", d.last() == "Sari sudah dekat lagi", d.last())
    val n = d.size
    t = 200_000; dm.evaluate(lat, lon, listOf(friend(5000.0, t - 60_000)), 1000, t)
    t = 220_000; dm.evaluate(lat, lon, listOf(friend(5000.0, 200_000 - 60_000)), 1000, t)
    check("posisi basi (>30 dtk) diabaikan", d.size == n, d.toString())

    println("\nHASIL: $ok lulus, $bad gagal"); exitProcess(if (bad == 0) 0 else 1)
}
