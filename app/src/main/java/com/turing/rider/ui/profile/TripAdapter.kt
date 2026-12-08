package com.turing.rider.ui.profile

import android.content.Context
import android.text.format.DateFormat
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.turing.rider.R
import com.turing.rider.data.TripEntity
import com.turing.rider.databinding.ItemTripBinding
import com.turing.rider.data.TrackCodec
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope
import java.util.Locale

fun formatDuration(ctx: Context, ms: Long): String {
    val min = (ms / 60_000L).toInt()
    return if (min >= 60) ctx.getString(R.string.nav_duration_hour_min, min / 60, min % 60)
    else ctx.getString(R.string.nav_duration_min, min)
}

class TripAdapter(
    private val showPlaces: Boolean = false,
    private val scope: CoroutineScope? = null,
    private val onClick: (TripEntity) -> Unit = {}
) : ListAdapter<TripEntity, TripAdapter.VH>(object : DiffUtil.ItemCallback<TripEntity>() {
    override fun areItemsTheSame(a: TripEntity, b: TripEntity) = a.id == b.id
    override fun areContentsTheSame(a: TripEntity, b: TripEntity) = a == b
}) {
    class VH(val b: ItemTripBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(p: ViewGroup, t: Int) = VH(ItemTripBinding.inflate(LayoutInflater.from(p.context), p, false))

    override fun onBindViewHolder(h: VH, i: Int) {
        val t = getItem(i); val ctx = h.itemView.context
        h.itemView.setOnClickListener { onClick(t) }
        h.b.tvTripDate.text = DateFormat.format("d MMM yyyy, HH:mm", t.id)
        h.b.tvTripDetail.text = ctx.getString(
            R.string.trip_row_fmt,
            String.format(Locale("id", "ID"), "%.1f", t.distanceM / 1000f),
            formatDuration(ctx, t.durationMs), t.maxSpeedKmh
        )
        bindPlaces(h, t)
    }

    /** Baris "Asal → Tujuan" (nama daerah dari titik awal dan akhir jalur). Hanya di layar riwayat. */
    private fun bindPlaces(h: VH, t: TripEntity) {
        val tv = h.b.tvTripPlaces
        tv.isVisible = false
        tv.tag = t.id
        val sc = scope
        if (!showPlaces || sc == null) return
        val pts = TrackCodec.decode(t.track)
        if (pts.size < 2) return
        sc.launch {
            val a = PlaceNamer.name(pts.first().first, pts.first().second)
            val z = t.dest.ifBlank { PlaceNamer.name(pts.last().first, pts.last().second).orEmpty() }
            if (tv.tag == t.id && (a != null || z.isNotEmpty())) {
                tv.text = "${a ?: "?"} → ${z.ifEmpty { "?" }}"
                tv.isVisible = true
            }
        }
    }
}
