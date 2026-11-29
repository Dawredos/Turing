package com.turing.rider.navigation

import org.osmdroid.util.GeoPoint

/** Hasil pencarian tempat (geocoding). */
data class Place(val name: String, val address: String, val point: GeoPoint)

/** Rute dari server routing: titik-titik jalur, jarak (meter), dan durasi (detik). */
data class RouteResult(
    val points: List<GeoPoint>,
    val distanceMeters: Double,
    val durationSeconds: Double
)

enum class NavStatus { IDLE, LOADING, ACTIVE, ARRIVED, ERROR }

data class NavState(
    val status: NavStatus = NavStatus.IDLE,
    val destination: GeoPoint? = null,
    val destinationName: String = "",
    val route: List<GeoPoint> = emptyList(),
    /** Naik setiap kali ada rute baru (termasuk rute ulang) supaya UI menggambar ulang polyline. */
    val routeVersion: Int = 0,
    /** Naik setiap navigasi baru dimulai (bukan rute ulang) supaya UI melakukan zoom ke seluruh rute. */
    val startId: Int = 0,
    val remainingMeters: Double = 0.0,
    val remainingSeconds: Double = 0.0,
    val etaMillis: Long = 0L,
    val rerouting: Boolean = false,
    /** Pesan galat sekali tampil (status ERROR). */
    val message: String? = null
)

/** State kotak pencarian tujuan. */
data class SearchUi(
    val visible: Boolean = false,
    val loading: Boolean = false,
    val results: List<Place> = emptyList(),
    val message: String? = null
)
