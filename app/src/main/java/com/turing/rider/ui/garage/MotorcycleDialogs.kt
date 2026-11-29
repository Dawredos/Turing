package com.turing.rider.ui.garage

import android.content.Context
import android.content.DialogInterface
import android.view.LayoutInflater
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.turing.rider.R
import com.turing.rider.data.MotorcycleEntity
import com.turing.rider.databinding.DialogMotorcycleFormBinding
import com.turing.rider.databinding.DialogUpdateOdometerBinding
import com.turing.rider.util.IdFormat
import java.util.Calendar

object MotorcycleDialogs {

    /** Dialog tambah (existing == null) atau ubah motor. Tetap terbuka jika input tidak valid. */
    fun showForm(
        context: Context,
        inflater: LayoutInflater,
        existing: MotorcycleEntity?,
        onSave: (MotorcycleEntity) -> Unit
    ) {
        val b = DialogMotorcycleFormBinding.inflate(inflater)

        if (existing != null) {
            b.etBrand.setText(existing.brand)
            b.etModel.setText(existing.model)
            b.etYear.setText(existing.year.toString())
            b.etPlate.setText(existing.plate)
            b.etOdometer.setText(existing.odometerKm.toString())
            b.etOilInterval.setText(existing.oilIntervalKm.toString())
            b.etAirInterval.setText(existing.airFilterIntervalKm.toString())
            b.etLastOil.setText(existing.lastOilChangeKm.toString())
            b.etLastAir.setText(existing.lastAirFilterKm.toString())
        } else {
            b.etOilInterval.setText(MotorcycleEntity.DEFAULT_OIL_INTERVAL_KM.toString())
            b.etAirInterval.setText(MotorcycleEntity.DEFAULT_AIR_FILTER_INTERVAL_KM.toString())
        }

        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(if (existing == null) R.string.form_title_add else R.string.form_title_edit)
            .setView(b.root)
            .setPositiveButton(R.string.action_save, null)
            .setNegativeButton(R.string.action_cancel, null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val result = validate(context, b, existing)
                if (result != null) {
                    onSave(result)
                    dialog.dismiss()
                }
            }
        }
        dialog.show()
    }

    private fun validate(
        ctx: Context,
        b: DialogMotorcycleFormBinding,
        existing: MotorcycleEntity?
    ): MotorcycleEntity? {
        val brand = b.etBrand.text.toString().trim()
        val model = b.etModel.text.toString().trim()
        val plate = b.etPlate.text.toString().trim().uppercase().replace(Regex("\\s+"), " ")
        val year = b.etYear.text.toString().trim().toIntOrNull()
        val odo = b.etOdometer.text.toString().trim().toIntOrNull()
        val oilInterval = b.etOilInterval.text.toString().trim().toIntOrNull()
        val airInterval = b.etAirInterval.text.toString().trim().toIntOrNull()
        val lastOilText = b.etLastOil.text.toString().trim()
        val lastAirText = b.etLastAir.text.toString().trim()
        val maxYear = Calendar.getInstance().get(Calendar.YEAR) + 1

        b.tilBrand.error = if (brand.isEmpty()) ctx.getString(R.string.error_brand_required) else null
        b.tilModel.error = if (model.isEmpty()) ctx.getString(R.string.error_model_required) else null
        b.tilPlate.error = if (plate.isEmpty()) ctx.getString(R.string.error_plate_required) else null
        b.tilYear.error =
            if (year == null || year !in 1950..maxYear) ctx.getString(R.string.error_year_invalid) else null
        b.tilOdometer.error =
            if (odo == null || odo < 0) ctx.getString(R.string.error_odometer_invalid) else null
        b.tilOilInterval.error =
            if (oilInterval == null || oilInterval <= 0) ctx.getString(R.string.error_interval_invalid) else null
        b.tilAirInterval.error =
            if (airInterval == null || airInterval <= 0) ctx.getString(R.string.error_interval_invalid) else null

        // Kosong = baru diganti sekarang (sama dengan odometer)
        val lastOil = if (lastOilText.isEmpty()) odo else lastOilText.toIntOrNull()
        val lastAir = if (lastAirText.isEmpty()) odo else lastAirText.toIntOrNull()
        b.tilLastOil.error = lastServiceError(ctx, lastOil, odo)
        b.tilLastAir.error = lastServiceError(ctx, lastAir, odo)

        val hasError = listOf(
            b.tilBrand, b.tilModel, b.tilPlate, b.tilYear, b.tilOdometer,
            b.tilOilInterval, b.tilAirInterval, b.tilLastOil, b.tilLastAir
        ).any { it.error != null }
        if (hasError) return null

        val base = existing ?: MotorcycleEntity(
            brand = brand, model = model, year = 0, plate = plate,
            odometerKm = 0, lastOilChangeKm = 0, lastAirFilterKm = 0
        )
        return base.copy(
            brand = brand, model = model, year = year!!, plate = plate,
            odometerKm = odo!!, lastOilChangeKm = lastOil!!, lastAirFilterKm = lastAir!!,
            oilIntervalKm = oilInterval!!, airFilterIntervalKm = airInterval!!
        )
    }

    private fun lastServiceError(ctx: Context, last: Int?, odo: Int?): String? = when {
        last == null || last < 0 -> ctx.getString(R.string.error_odometer_invalid)
        odo != null && last > odo -> ctx.getString(R.string.error_last_service_too_high)
        else -> null
    }

    /** Dialog perbarui odometer. Nilai baru tidak boleh lebih kecil dari saat ini. */
    fun showUpdateOdometer(
        context: Context,
        inflater: LayoutInflater,
        motorcycle: MotorcycleEntity,
        onSave: (Int) -> Unit
    ) {
        val b = DialogUpdateOdometerBinding.inflate(inflater)
        b.tvCurrentOdometer.text =
            context.getString(R.string.odo_dialog_current, IdFormat.km(motorcycle.odometerKm))
        b.etNewOdometer.setText(motorcycle.odometerKm.toString())
        b.etNewOdometer.setSelection(b.etNewOdometer.text?.length ?: 0)

        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.odo_dialog_title)
            .setView(b.root)
            .setPositiveButton(R.string.action_save, null)
            .setNegativeButton(R.string.action_cancel, null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val km = b.etNewOdometer.text.toString().trim().toIntOrNull()
                when {
                    km == null || km < 0 ->
                        b.tilNewOdometer.error = context.getString(R.string.error_odometer_invalid)
                    km < motorcycle.odometerKm ->
                        b.tilNewOdometer.error = context.getString(R.string.error_odometer_lower)
                    else -> {
                        onSave(km)
                        dialog.dismiss()
                    }
                }
            }
        }
        dialog.show()
    }
}
