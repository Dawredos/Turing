package com.turing.rider.customtrip

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.format.DateFormat
import android.view.LayoutInflater
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.turing.rider.R
import com.turing.rider.data.TuringDatabase
import com.turing.rider.databinding.ActivityCustomTripBinding
import com.turing.rider.databinding.ItemCustomPointBinding
import com.turing.rider.location.LocationHub
import com.turing.rider.navigation.NominatimClient
import com.turing.rider.navigation.OsrmClient
import com.turing.rider.ui.poster.TripPosterActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.osmdroid.util.GeoPoint
import java.util.Calendar
import java.util.Locale

/**
 * Kustom perjalanan: rakit perjalanan (simulasi, atau perjalanan yang lokasinya tidak sempat direkam) dari titik awal,
 * tempat yang dilewati, tujuan, kecepatan rata-rata, jarak, dan jumlah titik berhenti. Hasilnya dibuka di editor template
 * yang sama (semua gaya + simpan/bagikan) dan, bila dipilih, ikut disimpan ke riwayat perjalanan.
 */
class CustomTripActivity : AppCompatActivity() {

    private class RouteData(val sig: String, val legs: List<List<LatLon>>, val road: Boolean, val lengthM: Double)

    private lateinit var b: ActivityCustomTripBinding
    private val points = ArrayList<Waypoint>()
    private var startMs = System.currentTimeMillis()
    private var stops = 2
    private var route: RouteData? = null
    private var routeJob: Job? = null
    private var autoDistText: String? = null

    private val pickOnMap = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val d = r.data
        if (r.resultCode == RESULT_OK && d != null) {
            val name = d.getStringExtra(MapPickActivity.EXTRA_NAME).orEmpty().ifBlank { getString(R.string.custom_picked_point) }
            addPoint(Waypoint(d.getDoubleExtra(MapPickActivity.EXTRA_LAT, 0.0), d.getDoubleExtra(MapPickActivity.EXTRA_LON, 0.0), name))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        b = ActivityCustomTripBinding.inflate(layoutInflater)
        setContentView(b.root)
        ViewCompat.setOnApplyWindowInsetsListener(b.customRoot) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
        b.toolbar.setNavigationOnClickListener { finish() }

        b.btnAddSearch.setOnClickListener { askSearch() }
        b.btnAddMap.setOnClickListener {
            val last = points.lastOrNull()
            val i = Intent(this, MapPickActivity::class.java)
            if (last != null) i.putExtra(MapPickActivity.EXTRA_LAT, last.lat).putExtra(MapPickActivity.EXTRA_LON, last.lon)
            pickOnMap.launch(i)
        }
        b.btnAddHere.setOnClickListener { addHere() }
        b.btnStopsMinus.setOnClickListener { setStops(stops - 1) }
        b.btnStopsPlus.setOnClickListener { setStops(stops + 1) }
        b.btnDate.setOnClickListener { pickDateTime() }
        b.btnCompute.setOnClickListener { computeRoute() }
        b.btnCreate.setOnClickListener { create() }
        setStops(stops)
        showDate()
        renderPoints()
    }

    // ---------------------------------------------------------------- titik rute

    private fun addPoint(w: Waypoint) {
        points += w
        invalidateRoute()
        renderPoints()
    }

    private fun invalidateRoute() {
        route = null
        b.tvRouteInfo.text = ""
    }

    private fun renderPoints() {
        b.llPoints.removeAllViews()
        b.tvPointsEmpty.isVisible = points.isEmpty()
        val inf = LayoutInflater.from(this)
        points.forEachIndexed { i, w ->
            val row = ItemCustomPointBinding.inflate(inf, b.llPoints, false)
            row.tvRole.text = when {
                i == 0 -> getString(R.string.custom_role_start)
                i == points.size - 1 -> getString(R.string.custom_role_dest)
                else -> getString(R.string.custom_role_via_fmt, i)
            }
            row.tvName.text = w.name
            row.btnUp.isEnabled = i > 0
            row.btnDown.isEnabled = i < points.size - 1
            row.btnUp.setOnClickListener { move(i, i - 1) }
            row.btnDown.setOnClickListener { move(i, i + 1) }
            row.btnRemove.setOnClickListener { points.removeAt(i); invalidateRoute(); renderPoints() }
            b.llPoints.addView(row.root)
        }
    }

    private fun move(from: Int, to: Int) {
        if (to !in points.indices) return
        val w = points.removeAt(from); points.add(to, w)
        invalidateRoute(); renderPoints()
    }

    private fun addHere() {
        val loc = LocationHub.state.value.radarFix
        if (loc == null) { Toast.makeText(this, R.string.custom_no_location, Toast.LENGTH_LONG).show(); return }
        val gp = GeoPoint(loc.latitude, loc.longitude)
        lifecycleScope.launch {
            val name = withContext(Dispatchers.IO) { try { NominatimClient.reverse(gp) } catch (_: Exception) { null } }
            addPoint(Waypoint(gp.latitude, gp.longitude, name?.takeIf { it.isNotBlank() } ?: getString(R.string.custom_my_location)))
        }
    }

    private fun askSearch() {
        val input = EditText(this).apply { hint = getString(R.string.custom_search_hint); maxLines = 1; setSingleLine() }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val holder = FrameLayout(this).apply { setPadding(pad, pad / 2, pad, 0); addView(input) }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.custom_search_title)
            .setView(holder)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.custom_search_go) { _, _ -> search(input.text?.toString().orEmpty().trim()) }
            .show()
    }

    private fun search(q: String) {
        if (q.length < 2) return
        val loc = LocationHub.state.value.radarFix
        val near = loc?.let { GeoPoint(it.latitude, it.longitude) }
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) { try { NominatimClient.search(q, near) } catch (_: Exception) { null } }
            when {
                res == null -> Toast.makeText(this@CustomTripActivity, R.string.custom_search_failed, Toast.LENGTH_LONG).show()
                res.isEmpty() -> Toast.makeText(this@CustomTripActivity, R.string.custom_search_none, Toast.LENGTH_LONG).show()
                else -> {
                    val labels = res.map { if (it.address.isBlank()) it.name else "${it.name} \u2014 ${it.address}" }.toTypedArray()
                    MaterialAlertDialogBuilder(this@CustomTripActivity)
                        .setTitle(R.string.custom_search_pick_title)
                        .setItems(labels) { _, which ->
                            val p = res[which]
                            addPoint(Waypoint(p.point.latitude, p.point.longitude, p.name))
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
            }
        }
    }

    // ---------------------------------------------------------------- pengaturan

    private fun setStops(n: Int) {
        stops = n.coerceIn(0, CustomTripPlanner.MAX_STOPS)
        b.tvStops.text = stops.toString()
        b.btnStopsMinus.isEnabled = stops > 0
        b.btnStopsPlus.isEnabled = stops < CustomTripPlanner.MAX_STOPS
    }

    private fun showDate() {
        b.btnDate.text = getString(R.string.custom_date_fmt, DateFormat.format("d MMM yyyy, HH:mm", startMs).toString())
    }

    private fun pickDateTime() {
        val cal = Calendar.getInstance().apply { timeInMillis = startMs }
        DatePickerDialog(this, { _, y, m, d ->
            TimePickerDialog(this, { _, hh, mm ->
                cal.set(y, m, d, hh, mm, 0); cal.set(Calendar.MILLISECOND, 0)
                startMs = cal.timeInMillis
                showDate()
            }, cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), true).show()
        }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show()
    }

    // ---------------------------------------------------------------- rute

    private fun signature(pts: List<Waypoint>) = pts.joinToString("|") { String.format(Locale.US, "%.5f,%.5f", it.lat, it.lon) }

    private fun setBusy(busy: Boolean) {
        b.pbRoute.isVisible = busy
        b.btnCompute.isEnabled = !busy
        b.btnCreate.isEnabled = !busy
        if (busy) b.tvRouteInfo.setText(R.string.custom_computing)
    }

    private fun fmtKm(m: Double) = String.format(Locale("id", "ID"), "%.1f km", m / 1000.0)

    /** Hitung rute jalan per ruas lewat OSRM; ruas yang gagal diganti garis lurus (ditandai di keterangan). */
    private fun computeRoute(then: ((RouteData) -> Unit)? = null) {
        if (points.size < 2) { Toast.makeText(this, R.string.custom_err_need_points, Toast.LENGTH_LONG).show(); return }
        routeJob?.cancel()
        val pts = points.toList()
        val sig = signature(pts)
        setBusy(true)
        routeJob = lifecycleScope.launch {
            val data = withContext(Dispatchers.IO) { buildRoute(pts, sig) }
            setBusy(false)
            route = data
            b.tvRouteInfo.text = getString(if (data.road) R.string.custom_route_road_fmt else R.string.custom_route_straight_fmt, fmtKm(data.lengthM))
            val txt = String.format(Locale.US, "%.1f", data.lengthM / 1000.0)
            val cur = b.etDistance.text?.toString().orEmpty().trim()
            if (cur.isEmpty() || cur == autoDistText) { b.etDistance.setText(txt); autoDistText = txt }
            then?.invoke(data)
        }
    }

    private fun buildRoute(pts: List<Waypoint>, sig: String): RouteData {
        val legs = ArrayList<List<LatLon>>()
        var allRoad = true
        for (i in 0 until pts.size - 1) {
            val a = pts[i]; val c = pts[i + 1]
            val leg = try {
                OsrmClient.route(GeoPoint(a.lat, a.lon), GeoPoint(c.lat, c.lon)).points
                    .map { LatLon(it.latitude, it.longitude) }.takeIf { it.size >= 2 }
            } catch (_: Exception) { null }
            if (leg != null) legs += leg else { allRoad = false; legs += CustomTripPlanner.densify(a.ll, c.ll) }
            if (i < pts.size - 2) Thread.sleep(250) // server OSRM publik: jangan membanjiri
        }
        return RouteData(sig, legs, allRoad, CustomTripPlanner.lengthM(CustomTripPlanner.join(legs)))
    }

    // ---------------------------------------------------------------- buat template

    private fun num(s: CharSequence?): Double? = s?.toString()?.trim()?.replace(',', '.')?.toDoubleOrNull()

    private fun create() {
        val r = route?.takeIf { it.sig == signature(points) }
        if (r == null) {
            if (points.size < 2) { Toast.makeText(this, R.string.custom_err_need_points, Toast.LENGTH_LONG).show(); return }
            computeRoute { create() } // hitung dulu, lalu lanjut membuat template
            return
        }
        val distText = b.etDistance.text?.toString().orEmpty().trim()
        val override = if (distText.isEmpty() || distText == autoDistText) null else num(distText) ?: -1.0
        val input = PlanInput(
            points = points.toList(),
            avgKmh = b.etAvg.text?.toString()?.trim()?.toIntOrNull() ?: 0,
            maxKmh = b.etMax.text?.toString()?.trim()?.toIntOrNull() ?: 0,
            distanceKmOverride = override,
            stops = stops,
            stopMin = b.etStopMin.text?.toString()?.trim()?.toIntOrNull() ?: 0,
            startTimeMs = startMs
        )
        when (val out = CustomTripPlanner.plan(input, r.legs, r.road)) {
            is PlanOutcome.Invalid -> Toast.makeText(this, errorText(out.error), Toast.LENGTH_LONG).show()
            is PlanOutcome.Ok -> open(out.trip)
        }
    }

    private fun errorText(e: PlanError): Int = when (e) {
        PlanError.NEED_START_AND_DEST -> R.string.custom_err_need_points
        PlanError.BAD_SPEED -> R.string.custom_err_speed
        PlanError.BAD_MAX_SPEED -> R.string.custom_err_max_speed
        PlanError.BAD_DISTANCE -> R.string.custom_err_distance
        PlanError.BAD_STOPS -> R.string.custom_err_stops
        PlanError.BAD_STOP_MIN -> R.string.custom_err_stop_min
    }

    private fun open(ct: CustomTrip) {
        if (!b.swSave.isChecked) {
            startActivity(Intent(this, TripPosterActivity::class.java).putExtra(TripPosterActivity.EXTRA_CUSTOM_TRIP, ct.encode()))
            return
        }
        lifecycleScope.launch {
            val id = withContext(Dispatchers.IO) {
                val dao = TuringDatabase.get(applicationContext).tripDao()
                // Jangan menimpa perjalanan GPS asli yang kebetulan berwaktu mulai sama: geser 1 ms sampai bebas
                var id = ct.trip.id
                while (dao.byId(id) != null && CustomTripStore.load(applicationContext, id) == null) id++
                dao.upsert(ct.trip.copy(id = id).toEntity())
                CustomTripStore.save(applicationContext, id, ct.extras)
                id
            }
            startActivity(Intent(this@CustomTripActivity, TripPosterActivity::class.java).putExtra(TripPosterActivity.EXTRA_TRIP_ID, id))
        }
    }
}
