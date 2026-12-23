import com.turing.rider.radar.OfflineSendPolicy
import kotlin.system.exitProcess

private var ok = 0; private var bad = 0
private fun check(n: String, c: Boolean) { if (c) { ok++; println("PASS  $n") } else { bad++; println("FAIL  $n") } }

fun main() {
    // Simulasi 60 dtk: GPS 1 fix/dtk, loop detak tiap 3 dtk. Hitung kiriman.
    fun simulate(speed: Float?): List<Long> {
        val sent = ArrayList<Long>(); var last = Long.MIN_VALUE / 2
        var t = 0L
        while (t <= 60_000) {
            if (t % 1000 == 0L && OfflineSendPolicy.shouldSendOnFix(t, last, speed)) { sent += t; last = t }
            if (t % 3000 == 0L && OfflineSendPolicy.shouldSendOnHeartbeat(t, last)) { sent += t; last = t }
            t += 100
        }
        return sent
    }
    val moving = simulate(8f)
    val still = simulate(0f)
    val noSpeed = simulate(null)
    check("bergerak: ~1 kiriman/dtk (>=55 dan <=65 dalam 60 dtk)", moving.size in 55..65)
    check("bergerak: jarak antar kiriman tidak pernah < 0,9 dtk", moving.zipWithNext().all { it.second - it.first >= 900 })
    check("diam: tetap ~1 kiriman/3 dtk (18..22)", still.size in 18..22)
    check("fix tanpa kecepatan dianggap diam (detak 3 dtk)", noSpeed.size in 18..22)
    check("bergerak: tidak ada kiriman dobel dari detak", moving.zipWithNext().all { it.second != it.first })
    check("fix berdempetan (0,3 dtk) tidak dikirim dobel", !OfflineSendPolicy.shouldSendOnFix(1300, 1000, 8f))
    check("lambat di bawah ambang gerak (0,5 m/s) = diam", !OfflineSendPolicy.shouldSendOnFix(5000, 0, 0.5f))
    println("\nHASIL: $ok lulus, $bad gagal"); exitProcess(if (bad == 0) 0 else 1)
}
