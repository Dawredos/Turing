import com.turing.rider.customtrip.*
import com.turing.rider.data.TrackCodec
import kotlin.system.exitProcess

private var ok = 0; private var bad = 0
private fun check(n: String, c: Boolean, x: String = "") { if (c) { ok++; println("PASS  $n") } else { bad++; println("FAIL  $n $x") } }

fun main() {
    val bandung = LatLon(-6.9175, 107.6191); val garut = LatLon(-7.2279, 107.9087); val pang = LatLon(-7.6851, 108.6500)
    val wps = listOf(Waypoint(bandung.lat, bandung.lon, "Bandung"), Waypoint(garut.lat, garut.lon, "Garut"), Waypoint(pang.lat, pang.lon, "Pangandaran"))
    val legs = listOf(CustomTripPlanner.densify(bandung, garut), CustomTripPlanner.densify(garut, pang))
    val full = CustomTripPlanner.join(legs)
    val len = CustomTripPlanner.lengthM(full)

    check("haversine Bandung-Garut ~ 45-55 km (garis lurus)", CustomTripPlanner.haversineM(bandung, garut) in 40_000.0..60_000.0, "${CustomTripPlanner.haversineM(bandung, garut)}")
    check("densify: titik awal dan akhir tepat, jarak antar titik <= ~520 m", run {
        val d = CustomTripPlanner.densify(bandung, garut); d.first() == bandung && d.last() == garut &&
            d.zipWithNext().all { (a, b) -> CustomTripPlanner.haversineM(a, b) <= 520.0 } })
    check("join: titik sambung tidak ganda", full.size == legs.sumOf { it.size } - 1)

    // --- perencanaan dasar
    val base = PlanInput(wps, avgKmh = 60, maxKmh = 0, distanceKmOverride = null, stops = 3, stopMin = 15, startTimeMs = 1_700_000_000_000)
    val r = CustomTripPlanner.plan(base, legs, roadRouted = true) as PlanOutcome.Ok
    val t = r.trip.trip; val e = r.trip.extras
    check("jarak = panjang rute", Math.abs(t.distanceM - len) < 1.0, "${t.distanceM} vs $len")
    val expectedRide = len / (60 / 3.6) * 1000
    check("durasi = jarak/rata-rata + 3x15 menit", Math.abs(t.durationMs - (expectedRide + 3 * 15 * 60_000)) < 1000, "${t.durationMs}")
    check("akhir = awal + durasi, id = waktu mulai", t.endTime == t.id + t.durationMs && t.id == 1_700_000_000_000)
    check("kecepatan maks otomatis = 85 (1,4 x 60 dibulatkan 5) dan >= rata-rata+10", t.maxSpeedKmh == 85 && t.maxSpeedKmh >= 70, "${t.maxSpeedKmh}")
    check("tujuan = nama titik terakhir; via = titik tengah", t.dest == "Pangandaran" && e.via == listOf("Garut"))
    check("extras menyimpan rata-rata, jumlah & lama berhenti, jenis rute", e.avgKmh == 60 && e.stops == 3 && e.stopMin == 15 && e.roadRouted)

    // --- titik berhenti
    check("3 titik berhenti", e.stopPoints.size == 3)
    val trackPts = TrackCodec.decode(t.track).map { LatLon(it.first, it.second) }
    val distToRoute = e.stopPoints.map { sp -> trackPts.minOf { CustomTripPlanner.haversineM(LatLon(sp.first, sp.second), it) } }
    check("semua titik berhenti berada di rute (<= 700 m dari polyline)", distToRoute.all { it <= 700.0 }, distToRoute.toString())
    val along = e.stopPoints.map { sp -> CustomTripPlanner.lengthM(full.takeWhile { CustomTripPlanner.haversineM(it, LatLon(sp.first, sp.second)) > 1.0 }.let { it }) }
    val fr = e.stopPoints.map { sp -> full.indices.minByOrNull { CustomTripPlanner.haversineM(full[it], LatLon(sp.first, sp.second)) }!!.toDouble() / (full.size - 1) }
    check("titik berhenti berurutan dan terbagi rata (25%, 50%, 75% +-3%)", fr.zipWithNext().all { it.first < it.second } &&
        Math.abs(fr[0] - 0.25) < 0.03 && Math.abs(fr[1] - 0.5) < 0.03 && Math.abs(fr[2] - 0.75) < 0.03, fr.toString())
    check("0 titik berhenti -> tanpa titik & tanpa tambahan durasi", run {
        val o = CustomTripPlanner.plan(base.let { PlanInput(it.points, 60, 0, null, 0, 15, it.startTimeMs) }, legs, false) as PlanOutcome.Ok
        o.trip.extras.stopPoints.isEmpty() && Math.abs(o.trip.trip.durationMs - expectedRide) < 1000 })

    // --- override jarak & kecepatan maks manual
    val o2 = CustomTripPlanner.plan(PlanInput(wps, 50, 110, 300.0, 2, 20, 5_000L), legs, false) as PlanOutcome.Ok
    check("override jarak 300 km dipakai (bukan panjang rute)", Math.abs(o2.trip.trip.distanceM - 300_000f) < 1f)
    check("durasi dari jarak override: 300/50 = 6 jam + 2x20 menit", Math.abs(o2.trip.trip.durationMs - (6 * 3_600_000L + 2 * 20 * 60_000L)) < 1000)
    check("kecepatan maks manual 110 dipakai", o2.trip.trip.maxSpeedKmh == 110)

    // --- perkecil titik
    val big = List(5000) { LatLon(-6.9 - it * 0.0001, 107.6 + it * 0.0001) }
    val ds = CustomTripPlanner.downsample(big)
    check("downsample <= 300 titik dan mempertahankan awal/akhir", ds.size == 300 && ds.first() == big.first() && ds.last() == big.last())
    val o3 = CustomTripPlanner.plan(PlanInput(wps, 60, 0, null, 1, 10, 1L), listOf(big), true) as PlanOutcome.Ok
    check("track hasil plan <= 300 titik (muat di database)", TrackCodec.decode(o3.trip.trip.track).size <= 300)

    // --- validasi
    fun inv(i: PlanInput) = (CustomTripPlanner.plan(i, legs, false) as? PlanOutcome.Invalid)?.error
    check("kurang dari 2 titik ditolak", inv(PlanInput(wps.take(1), 60, 0, null, 0, 0, 0)) == PlanError.NEED_START_AND_DEST)
    check("kecepatan 0 / 300 ditolak", inv(PlanInput(wps, 0, 0, null, 0, 0, 0)) == PlanError.BAD_SPEED && inv(PlanInput(wps, 300, 0, null, 0, 0, 0)) == PlanError.BAD_SPEED)
    check("maks < rata-rata ditolak", inv(PlanInput(wps, 80, 60, null, 0, 0, 0)) == PlanError.BAD_MAX_SPEED)
    check("jarak 0 / 99999 km ditolak", inv(PlanInput(wps, 60, 0, 0.0, 0, 0, 0)) == PlanError.BAD_DISTANCE && inv(PlanInput(wps, 60, 0, 99999.0, 0, 0, 0)) == PlanError.BAD_DISTANCE)
    check("21 titik berhenti / 241 menit ditolak", inv(PlanInput(wps, 60, 0, null, 21, 0, 0)) == PlanError.BAD_STOPS && inv(PlanInput(wps, 60, 0, null, 1, 241, 0)) == PlanError.BAD_STOP_MIN)

    // --- serialisasi (Intent / penyimpanan)
    val special = CustomTrip(PlannedTrip(42L, 99L, 1234.5f, 90, 777L, r.trip.trip.track, "Kafe \"Bintang\" & Co = ok\nbaris2"),
        TripExtras(55, 4, 12, listOf(-6.9 to 107.6, -7.1 to 107.9), listOf("Garut", "Tasik & Ciamis=\u00e9"), true))
    val back = CustomTrip.decode(special.encode())
    check("encode/decode CustomTrip bulat-balik (karakter khusus)", back != null && back.trip == special.trip &&
        back.extras.avgKmh == 55 && back.extras.stops == 4 && back.extras.stopMin == 12 && back.extras.via == special.extras.via && back.extras.roadRouted &&
        back.extras.stopPoints.size == 2 && Math.abs(back.extras.stopPoints[0].first + 6.9) < 1e-4, back.toString())
    check("decode data rusak -> null (tidak crash)", CustomTrip.decode("sampah") == null && TripExtras.parse("") != null)

    println("\nHASIL: $ok lulus, $bad gagal"); exitProcess(if (bad == 0) 0 else 1)
}
