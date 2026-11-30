package com.turing.rider.ui.profile

import android.content.Context
import android.text.format.DateFormat
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.turing.rider.R
import com.turing.rider.data.TripEntity
import com.turing.rider.databinding.ItemTripBinding
import java.util.Locale

fun formatDuration(ctx: Context, ms: Long): String {
    val min = (ms / 60_000L).toInt()
    return if (min >= 60) ctx.getString(R.string.nav_duration_hour_min, min / 60, min % 60)
    else ctx.getString(R.string.nav_duration_min, min)
}

class TripAdapter : ListAdapter<TripEntity, TripAdapter.VH>(object : DiffUtil.ItemCallback<TripEntity>() {
    override fun areItemsTheSame(a: TripEntity, b: TripEntity) = a.id == b.id
    override fun areContentsTheSame(a: TripEntity, b: TripEntity) = a == b
}) {
    class VH(val b: ItemTripBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(p: ViewGroup, t: Int) = VH(ItemTripBinding.inflate(LayoutInflater.from(p.context), p, false))

    override fun onBindViewHolder(h: VH, i: Int) {
        val t = getItem(i); val ctx = h.itemView.context
        h.b.tvTripDate.text = DateFormat.format("d MMM yyyy, HH:mm", t.id)
        h.b.tvTripDetail.text = ctx.getString(
            R.string.trip_row_fmt,
            String.format(Locale("id", "ID"), "%.1f", t.distanceM / 1000f),
            formatDuration(ctx, t.durationMs), t.maxSpeedKmh
        )
    }
}
