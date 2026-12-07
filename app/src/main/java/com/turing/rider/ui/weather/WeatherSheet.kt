package com.turing.rider.ui.weather

import android.location.Location
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import androidx.core.view.isVisible
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.turing.rider.R
import com.turing.rider.databinding.ItemWeatherHourBinding
import com.turing.rider.databinding.ItemWeatherRowBinding
import com.turing.rider.databinding.SheetWeatherBinding
import com.turing.rider.navigation.NavStatus
import com.turing.rider.navigation.NominatimClient
import com.turing.rider.navigation.Place
import com.turing.rider.ui.map.MapViewModel
import com.turing.rider.weather.RouteReport
import com.turing.rider.weather.RouteRow
import com.turing.rider.weather.RouteWeather
import com.turing.rider.weather.WPoint
import com.turing.rider.weather.WeatherApi
import com.turing.rider.weather.WeatherText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.osmdroid.util.GeoPoint
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.roundToInt

/**
 * Cuaca dari tombol di peta: kartu cuaca sekarang (suhu, kondisi, angin, UV, terasa seperti), prakiraan per jam dan 3 hari,
 * serta - bila ada rute aktif - ringkasan rute ("Rute aman, hujan 40% di km 25") dan cuaca di tujuan/titik rute.
 * Tanpa navigasi, cuaca untuk lokasi sendiri atau tempat yang dicari.
 */
class WeatherSheet : BottomSheetDialogFragment() {
    private var _b: SheetWeatherBinding? = null
    private val b get() = _b!!
    private val vm: MapViewModel by viewModels({ requireParentFragment() })

    private var place: Place? = null // null = lokasi saya
    private var nameJob: Job? = null
    private var job: Job? = null
    private val hourFmt = SimpleDateFormat("HH:mm", Locale.getDefault())

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View =
        SheetWeatherBinding.inflate(i, c, false).also { _b = it }.root

    override fun onDestroyView() {
        job?.cancel()
        nameJob?.cancel()
        _b = null
        super.onDestroyView()
    }

    override fun onViewCreated(v: View, s: Bundle?) {
        b.btnSearchPlace.setOnClickListener { askPlace() }
        b.btnMyLoc.setOnClickListener { place = null; load() }
        load()
    }

    private fun askPlace() {
        val input = EditText(requireContext()).apply {
            hint = getString(R.string.wx_search_hint)
            setSingleLine()
        }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val box = android.widget.FrameLayout(requireContext()).apply { setPadding(pad, pad / 2, pad, 0); addView(input) }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.wx_search_title)
            .setView(box)
            .setPositiveButton(R.string.wx_search_go) { _, _ -> search(input.text.toString()) }
            .setNegativeButton(R.string.common_cancel, null)
            .show()
    }

    private fun search(q: String) {
        if (q.trim().length < 3) return
        b.progress.isVisible = true
        viewLifecycleOwner.lifecycleScope.launch {
            val near = vm.state.value.lastLocation?.let { GeoPoint(it.latitude, it.longitude) }
            val results = try {
                withContext(Dispatchers.IO) { NominatimClient.search(q.trim(), near) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList()
            }
            val bb = _b ?: return@launch
            bb.progress.isVisible = false
            if (results.isEmpty()) {
                showError(getString(R.string.wx_search_none)); return@launch
            }
            val top = results.take(6)
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.wx_search_title)
                .setItems(top.map { it.name.ifBlank { it.address } }.toTypedArray()) { _, i ->
                    place = top[i]
                    load()
                }
                .show()
        }
    }

    private fun showError(msg: String) {
        val bb = _b ?: return
        bb.tvError.text = msg
        bb.tvError.isVisible = true
    }

    private suspend fun myLocation(): Location? {
        vm.state.value.lastLocation?.let { return it }
        return withTimeoutOrNull(4_000) {
            suspendCancellableCoroutine<Location?> { c -> vm.fetchLastKnown { loc -> if (c.isActive) c.resume(loc) } }
        }
    }

    private fun load() {
        job?.cancel()
        b.progress.isVisible = true
        b.tvError.isVisible = false
        job = viewLifecycleOwner.lifecycleScope.launch {
            val loc = myLocation()
            val sel = place
            val point = sel?.point ?: loc?.let { GeoPoint(it.latitude, it.longitude) }
            val nav = vm.nav.value
            val hasRoute = nav.status == NavStatus.ACTIVE && nav.route.size >= 2 && loc != null
            if (point == null) {
                _b?.progress?.isVisible = false
                showError(getString(R.string.wx_no_location))
                return@launch
            }
            try {
                var report: RouteReport? = null
                val main: WPoint = coroutineScope {
                    val routeJob = if (hasRoute) async(Dispatchers.IO) {
                        try { RouteWeather.build(requireContext().applicationContext, nav, loc!!) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
                    } else null
                    val mainJob = async(Dispatchers.IO) { WeatherApi.fetch(listOf(point), 72).first() }
                    report = routeJob?.await()
                    mainJob.await()
                }
                val bb = _b ?: return@launch
                bb.progress.isVisible = false
                render(sel?.name?.ifBlank { null } ?: getString(R.string.wx_my_location), main, report)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _b?.progress?.isVisible = false
                showError(getString(R.string.wx_error))
            }
        }
    }

    private fun render(label: String, w: WPoint, route: RouteReport?) {
        val ctx = requireContext()
        b.tvPlace.text = label

        // Rute: ringkasan + cuaca tujuan + titik-titik rute
        nameJob?.cancel()
        b.cardRoute.isVisible = route != null
        b.llRoute.removeAllViews()
        val titleViews = ArrayList<Pair<RouteRow, android.widget.TextView>>()
        if (route != null) {
            b.tvRouteSummary.text = (if (route.safe) "✅ " else "⚠️ ") + route.summary
            b.tvDest.text = route.destLine
            for (r in route.rows) {
                val row = ItemWeatherRowBinding.inflate(layoutInflater, b.llRoute, false)
                row.tvREmoji.text = WeatherText.emoji(r.hour.code, r.hour.day)
                row.tvRTitle.text = rowTitle(r, NominatimClient.cachedName(r.point))
                titleViews += r to row.tvRTitle
                row.tvRSub.text = WeatherText.describe(ctx, r.hour.code)
                row.tvRRight.text = getString(R.string.wx_temp_fmt, r.hour.temp.roundToInt()) + "  " + getString(R.string.wx_pop_fmt, r.hour.pop)
                b.llRoute.addView(row.root)
            }
        }

        if (route != null) resolveNames(route, titleViews)

        // Kartu sekarang
        val cur = w.current
        val h0 = w.hours.firstOrNull()
        b.cardNow.isVisible = cur != null
        if (cur != null) {
            b.tvEmoji.text = WeatherText.emoji(cur.code, cur.day)
            b.tvTemp.text = getString(R.string.wx_temp_fmt, cur.temp.roundToInt())
            b.tvCond.text = WeatherText.describe(ctx, cur.code)
            val uv = h0?.uv ?: 0.0
            b.tvDetails.text = getString(
                R.string.wx_details_fmt, cur.feels.roundToInt(), cur.wind.roundToInt(), uv.roundToInt(),
                WeatherText.uvLabel(ctx, uv), h0?.pop ?: 0
            )
        }

        // Per jam (12 jam)
        b.llHourly.removeAllViews()
        val next = w.hours.take(12)
        b.tvHourlyTitle.isVisible = next.isNotEmpty()
        b.scrollHourly.isVisible = next.isNotEmpty()
        next.forEachIndexed { i, h ->
            val it = ItemWeatherHourBinding.inflate(layoutInflater, b.llHourly, false)
            it.tvHTime.text = if (i == 0) getString(R.string.wx_now_label) else hourFmt.format(Date(h.time * 1000))
            it.tvHEmoji.text = WeatherText.emoji(h.code, h.day)
            it.tvHTemp.text = getString(R.string.wx_temp_fmt, h.temp.roundToInt())
            it.tvHPop.text = getString(R.string.wx_pop_fmt, h.pop)
            b.llHourly.addView(it.root)
        }

        // 3 hari: dikelompokkan per tanggal setempat dari data per jam
        b.llDaily.removeAllViews()
        val days = daily(w)
        b.tvDailyTitle.isVisible = days.isNotEmpty()
        val dayFmt = SimpleDateFormat("EEE, d MMM", Locale.getDefault())
        days.forEachIndexed { i, d ->
            val row = ItemWeatherRowBinding.inflate(layoutInflater, b.llDaily, false)
            row.tvREmoji.text = WeatherText.emoji(d.code, true)
            row.tvRTitle.text = when (i) {
                0 -> getString(R.string.wx_today)
                1 -> getString(R.string.wx_tomorrow)
                else -> dayFmt.format(Date(d.dayStartMs))
            }
            row.tvRSub.text = WeatherText.describe(ctx, d.code)
            row.tvRRight.text = getString(R.string.wx_range_fmt, d.min.roundToInt(), d.max.roundToInt(), d.pop)
            b.llDaily.addView(row.root)
        }
    }

    private fun rowTitle(r: RouteRow, name: String?): String {
        val t = RouteWeather.time(r.etaMs)
        return when {
            r.isDest -> getString(R.string.wx_row_dest, t)
            name != null -> getString(R.string.wx_row_point_named, r.km, name, t)
            else -> getString(R.string.wx_row_point, r.km, t)
        }
    }

    /** Isi nama daerah tiap titik rute bertahap (Nominatim: 1 permintaan/detik), lalu perbarui ringkasan. */
    private fun resolveNames(route: RouteReport, views: List<Pair<RouteRow, android.widget.TextView>>) {
        val names = HashMap<RouteRow, String>()
        val destName = route.destName
        nameJob = viewLifecycleOwner.lifecycleScope.launch {
            for ((row, tv) in views) {
                if (row.isDest) { destName?.let { names[row] = it }; continue }
                var name = NominatimClient.cachedName(row.point)
                if (name == null) {
                    name = try {
                        withContext(Dispatchers.IO) { NominatimClient.reverse(row.point) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        null
                    }
                    kotlinx.coroutines.delay(1_100) // patuhi batas 1 permintaan/detik
                }
                if (_b == null) return@launch
                if (name != null) {
                    names[row] = name
                    tv.text = rowTitle(row, name)
                    b.tvRouteSummary.text = (if (route.safe) "✅ " else "⚠️ ") + RouteWeather.summary(requireContext(), route.rows) { names[it] }
                }
            }
        }
    }

    private class Day(val dayStartMs: Long, val min: Double, val max: Double, val pop: Int, val code: Int)

    private fun daily(w: WPoint): List<Day> {
        val cal = Calendar.getInstance()
        val groups = LinkedHashMap<Long, MutableList<com.turing.rider.weather.WHour>>()
        for (h in w.hours) {
            cal.timeInMillis = h.time * 1000
            cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0); cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
            groups.getOrPut(cal.timeInMillis) { ArrayList() }.add(h)
        }
        return groups.entries.take(3).map { (start, hs) ->
            // Kondisi hari itu = jam siang dengan cuaca paling berat (prioritaskan 06-21)
            val daytime = hs.filter { Calendar.getInstance().apply { timeInMillis = it.time * 1000 }.get(Calendar.HOUR_OF_DAY) in 6..21 }.ifEmpty { hs }
            val worst = daytime.maxByOrNull { WeatherText.severity(it.code) * 1000 + it.pop } ?: hs.first()
            Day(start, hs.minOf { it.temp }, hs.maxOf { it.temp }, hs.maxOf { it.pop }, worst.code)
        }
    }

    companion object {
        fun show(fm: FragmentManager) {
            if (fm.findFragmentByTag("weather") != null) return
            WeatherSheet().show(fm, "weather")
        }
    }
}
