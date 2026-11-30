package com.turing.rider.social

/** Menandai apakah UI aplikasi sedang tampil (dipanggil dari MainActivity.onStart/onStop). */
object AppVisibility {
    @Volatile
    private var started = 0

    val isForeground: Boolean get() = started > 0

    fun started() { started++ }
    fun stopped() { if (started > 0) started-- }
}
