package com.turing.rider.ui.garage

import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.PopupMenu
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.turing.rider.R
import com.turing.rider.data.MotorcycleEntity
import com.turing.rider.data.ServiceLevel
import com.turing.rider.data.ServiceStatus
import com.turing.rider.data.airFilterStatus
import com.turing.rider.data.oilStatus
import com.turing.rider.databinding.ItemMotorcycleBinding
import com.turing.rider.databinding.ViewServiceRowBinding
import com.turing.rider.util.IdFormat

class MotorcycleAdapter(private val listener: Listener) :
    ListAdapter<MotorcycleEntity, MotorcycleAdapter.VH>(Diff) {

    interface Listener {
        fun onUpdateOdometer(motorcycle: MotorcycleEntity)
        fun onOilChanged(motorcycle: MotorcycleEntity)
        fun onAirFilterChanged(motorcycle: MotorcycleEntity)
        fun onEdit(motorcycle: MotorcycleEntity)
        fun onDelete(motorcycle: MotorcycleEntity)
    }

    class VH(val binding: ItemMotorcycleBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(ItemMotorcycleBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: VH, position: Int) {
        val m = getItem(position)
        val b = holder.binding
        val ctx = b.root.context

        b.tvBikeName.text = "${m.brand} ${m.model}"
        b.tvBikeSubtitle.text = ctx.getString(R.string.garage_bike_subtitle, m.year)
        b.tvPlate.text = m.plate
        b.tvOdometer.text = IdFormat.km(m.odometerKm)

        bindService(b.rowOil, R.string.service_oil_title, m.oilStatus(), m.oilIntervalKm)
        bindService(b.rowAirFilter, R.string.service_air_title, m.airFilterStatus(), m.airFilterIntervalKm)

        b.btnUpdateOdometer.setOnClickListener { listener.onUpdateOdometer(m) }
        b.btnOilDone.setOnClickListener { listener.onOilChanged(m) }
        b.btnAirFilterDone.setOnClickListener { listener.onAirFilterChanged(m) }

        b.btnMore.setOnClickListener { anchor ->
            PopupMenu(anchor.context, anchor).apply {
                menuInflater.inflate(R.menu.menu_motorcycle_item, menu)
                setOnMenuItemClickListener { item ->
                    when (item.itemId) {
                        R.id.action_edit -> listener.onEdit(m)
                        R.id.action_delete -> listener.onDelete(m)
                    }
                    true
                }
            }.show()
        }
    }

    private fun bindService(
        row: ViewServiceRowBinding,
        titleRes: Int,
        status: ServiceStatus,
        intervalKm: Int
    ) {
        val ctx = row.root.context
        val (colorRes, levelRes) = when (status.level) {
            ServiceLevel.AMAN -> R.color.turing_primary to R.string.service_level_ok
            ServiceLevel.SEGERA -> R.color.turing_warning to R.string.service_level_soon
            ServiceLevel.LEWAT -> R.color.turing_error to R.string.service_level_overdue
        }
        val color = ContextCompat.getColor(ctx, colorRes)

        row.tvServiceTitle.setText(titleRes)
        row.tvServiceLevel.setText(levelRes)
        row.tvServiceLevel.setTextColor(color)
        row.progressService.setIndicatorColor(color)
        row.progressService.setProgressCompat(status.progress, true)
        row.tvServiceDetail.text =
            if (status.level == ServiceLevel.LEWAT) {
                ctx.getString(R.string.service_detail_overdue, IdFormat.km(-status.remainingKm))
            } else {
                ctx.getString(
                    R.string.service_detail_remaining,
                    IdFormat.km(status.remainingKm),
                    IdFormat.km(intervalKm)
                )
            }
    }

    private object Diff : DiffUtil.ItemCallback<MotorcycleEntity>() {
        override fun areItemsTheSame(a: MotorcycleEntity, b: MotorcycleEntity) = a.id == b.id
        override fun areContentsTheSame(a: MotorcycleEntity, b: MotorcycleEntity) = a == b
    }
}
