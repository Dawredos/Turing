package com.turing.rider.data

enum class ServiceLevel { AMAN, SEGERA, LEWAT }

/**
 * @param progress    0..100, persentase interval yang sudah terpakai
 * @param remainingKm sisa km sampai jadwal servis (negatif jika sudah lewat)
 */
data class ServiceStatus(
    val progress: Int,
    val remainingKm: Int,
    val level: ServiceLevel
)

private const val WARNING_THRESHOLD_PERCENT = 80L

fun computeServiceStatus(odometerKm: Int, lastServiceKm: Int, intervalKm: Int): ServiceStatus {
    val used = (odometerKm - lastServiceKm).coerceAtLeast(0)
    val remaining = intervalKm - used
    val progress = if (intervalKm <= 0) 100 else ((used * 100L) / intervalKm).toInt().coerceIn(0, 100)
    val level = when {
        intervalKm <= 0 || used >= intervalKm -> ServiceLevel.LEWAT
        used * 100L >= intervalKm * WARNING_THRESHOLD_PERCENT -> ServiceLevel.SEGERA
        else -> ServiceLevel.AMAN
    }
    return ServiceStatus(progress, remaining, level)
}

fun MotorcycleEntity.oilStatus(): ServiceStatus =
    computeServiceStatus(odometerKm, lastOilChangeKm, oilIntervalKm)

fun MotorcycleEntity.airFilterStatus(): ServiceStatus =
    computeServiceStatus(odometerKm, lastAirFilterKm, airFilterIntervalKm)
