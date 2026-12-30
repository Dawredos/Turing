package com.turing.rider.ui.profile

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.format.DateFormat
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.datepicker.MaterialDatePicker
import com.turing.rider.R
import com.turing.rider.data.TuringDatabase
import com.turing.rider.databinding.ActivityTripHistoryBinding
import com.turing.rider.ui.poster.TripPosterActivity
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/** Seluruh riwayat perjalanan dengan filter rentang tanggal; ketuk satu perjalanan untuk membuat template. */
class TripHistoryActivity : AppCompatActivity() {

    private lateinit var b: ActivityTripHistoryBinding
    private lateinit var adapter: TripAdapter
    private var from: Long? = null
    private var to: Long? = null
    private var job: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        b = ActivityTripHistoryBinding.inflate(layoutInflater)
        setContentView(b.root)
        ViewCompat.setOnApplyWindowInsetsListener(b.historyRoot) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
        b.toolbar.setNavigationOnClickListener { finish() }

        adapter = TripAdapter(showPlaces = true, scope = lifecycleScope) { t ->
            startActivity(Intent(this, TripPosterActivity::class.java).putExtra(TripPosterActivity.EXTRA_TRIP_ID, t.id))
        }
        b.rvHistory.layoutManager = LinearLayoutManager(this)
        b.rvHistory.adapter = adapter

        b.btnDates.setOnClickListener { pickRange() }
        b.btnCustomTrip.setOnClickListener { startActivity(Intent(this, com.turing.rider.customtrip.CustomTripActivity::class.java)) }
        b.btnResetDates.setOnClickListener { from = null; to = null; refresh() }
        refresh()
    }

    private fun pickRange() {
        val picker = MaterialDatePicker.Builder.dateRangePicker()
            .setTitleText(R.string.hist_pick_date)
            .build()
        picker.addOnPositiveButtonClickListener { sel ->
            val s = sel.first
            val e = sel.second
            if (s != null && e != null) {
                from = utcDayToLocalStart(s)
                to = utcDayToLocalStart(e) + DAY_MS - 1
                refresh()
            }
        }
        picker.show(supportFragmentManager, "range")
    }

    /** Date picker memberi tengah malam UTC; ubah ke awal hari yang sama di zona waktu perangkat. */
    private fun utcDayToLocalStart(utcMs: Long): Long {
        val u = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = utcMs }
        return Calendar.getInstance().apply {
            clear()
            set(u.get(Calendar.YEAR), u.get(Calendar.MONTH), u.get(Calendar.DAY_OF_MONTH), 0, 0, 0)
        }.timeInMillis
    }

    private fun refresh() {
        val f = from
        val t = to
        b.btnResetDates.isVisible = f != null
        b.btnDates.text = if (f != null && t != null)
            "${DateFormat.format("d MMM yyyy", f)} – ${DateFormat.format("d MMM yyyy", t)}"
        else getString(R.string.hist_pick_date)
        val dao = TuringDatabase.get(this).tripDao()
        job?.cancel()
        job = lifecycleScope.launch {
            val flow = if (f != null && t != null) dao.observeBetween(f, t) else dao.observeRecent(5000)
            flow.collect { list ->
                adapter.submitList(list)
                b.tvEmpty.isVisible = list.isEmpty()
                val km = list.sumOf { it.distanceM.toDouble() } / 1000.0
                b.tvSummary.text = getString(R.string.hist_summary, list.size, String.format(Locale("id", "ID"), "%.1f", km))
            }
        }
    }

    companion object {
        private const val DAY_MS = 86_400_000L
    }
}
