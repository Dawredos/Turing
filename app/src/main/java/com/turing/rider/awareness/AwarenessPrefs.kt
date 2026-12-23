package com.turing.rider.awareness

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Pengaturan pengumuman suara + peringatan. Semua aktif secara bawaan; bisa dimatikan terpisah di menu Interkom. */
object AwarenessPrefs {
    private const val PREFS = "awareness"
    private const val K_JOIN = "join_leave"
    private const val K_BAT = "battery"
    private const val K_DIST = "distance"
    private const val K_DIST_M = "distance_m"

    const val DISTANCE_MIN_M = 200
    const val DISTANCE_MAX_M = 3_000
    const val DISTANCE_DEFAULT_M = 1_000

    private var prefs: android.content.SharedPreferences? = null
    private val _joinLeave = MutableStateFlow(true)
    private val _battery = MutableStateFlow(true)
    private val _distance = MutableStateFlow(true)
    private val _distanceM = MutableStateFlow(DISTANCE_DEFAULT_M)

    val joinLeave: StateFlow<Boolean> = _joinLeave.asStateFlow()
    val battery: StateFlow<Boolean> = _battery.asStateFlow()
    val distance: StateFlow<Boolean> = _distance.asStateFlow()
    val distanceM: StateFlow<Int> = _distanceM.asStateFlow()

    @Synchronized
    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p
        _joinLeave.value = p.getBoolean(K_JOIN, true)
        _battery.value = p.getBoolean(K_BAT, true)
        _distance.value = p.getBoolean(K_DIST, true)
        _distanceM.value = p.getInt(K_DIST_M, DISTANCE_DEFAULT_M).coerceIn(DISTANCE_MIN_M, DISTANCE_MAX_M)
    }

    fun setJoinLeave(on: Boolean) { prefs?.edit()?.putBoolean(K_JOIN, on)?.apply(); _joinLeave.value = on }
    fun setBattery(on: Boolean) { prefs?.edit()?.putBoolean(K_BAT, on)?.apply(); _battery.value = on }
    fun setDistance(on: Boolean) { prefs?.edit()?.putBoolean(K_DIST, on)?.apply(); _distance.value = on }
    fun setDistanceM(m: Int) {
        val v = m.coerceIn(DISTANCE_MIN_M, DISTANCE_MAX_M)
        prefs?.edit()?.putInt(K_DIST_M, v)?.apply(); _distanceM.value = v
    }
}

/** Baterai perangkat ini. Memakai broadcast sticky: tidak perlu mendaftarkan receiver. */
object BatteryReader {
    fun read(context: Context): BatteryInfo? {
        val i: Intent = context.applicationContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        if (level < 0 || scale <= 0) return null
        val status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL || plugged != 0
        return BatteryInfo((level * 100 / scale).coerceIn(0, 100), charging)
    }
}
