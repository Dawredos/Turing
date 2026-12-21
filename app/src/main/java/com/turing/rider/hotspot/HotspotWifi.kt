package com.turing.rider.hotspot

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.SoftApConfiguration
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.net.Inet4Address
import java.net.NetworkInterface

/** Informasi jaringan hotspot milik Host yang dimasukkan ke QR. */
data class HotspotNetInfo(val ssid: String, val password: String, val security: String, val hostIp: String?)

/**
 * Sisi Host: menyalakan hotspot lewat API Android resmi [WifiManager.startLocalOnlyHotspot] (API 26+).
 * Hotspot ini lokal-saja (tanpa internet), SSID/sandi dibuat sistem. Butuh izin NEARBY_WIFI_DEVICES (Android 13+)
 * atau ACCESS_FINE_LOCATION + layanan lokasi aktif (Android 8-12). Tidak mengubah hotspot/tethering seluler milik pengguna.
 */
class HotspotHostWifi(context: Context) {
    interface Callback {
        fun onReady(info: HotspotNetInfo)
        fun onFailed(message: String)
        /** Sistem mematikan hotspot (mis. pengguna menyalakan tethering sendiri atau Wi-Fi dimatikan). */
        fun onStopped()
    }

    private val appContext = context.applicationContext
    private val wifi = appContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var reservation: WifiManager.LocalOnlyHotspotReservation? = null
    @Volatile private var stopping = false

    fun start(cb: Callback) {
        stopping = false
        try {
            wifi.startLocalOnlyHotspot(object : WifiManager.LocalOnlyHotspotCallback() {
                override fun onStarted(r: WifiManager.LocalOnlyHotspotReservation) {
                    reservation = r
                    val info = infoOf(r)
                    if (info == null) {
                        close()
                        cb.onFailed("Hotspot menyala tetapi konfigurasinya tidak terbaca.")
                    } else {
                        cb.onReady(info.copy(hostIp = detectHostIp()))
                    }
                }

                override fun onStopped() {
                    if (!stopping) cb.onStopped()
                }

                override fun onFailed(reason: Int) {
                    cb.onFailed(
                        when (reason) {
                            ERROR_NO_CHANNEL -> "Tidak ada kanal Wi-Fi yang tersedia untuk hotspot."
                            ERROR_INCOMPATIBLE_MODE -> "Hotspot tidak bisa dinyalakan: matikan Hotspot/Tethering seluler atau mode pesawat lalu coba lagi."
                            ERROR_TETHERING_DISALLOWED -> "Hotspot dilarang oleh kebijakan perangkat."
                            else -> "Gagal menyalakan hotspot (kode $reason). Pastikan Wi-Fi dan Lokasi aktif."
                        }
                    )
                }
            }, handler)
        } catch (e: SecurityException) {
            cb.onFailed("Izin hotspot belum diberikan (Perangkat Wi-Fi sekitar / Lokasi).")
        } catch (e: IllegalStateException) {
            cb.onFailed("Hotspot tidak dapat dinyalakan saat ini: ${e.message ?: "kondisi perangkat tidak mendukung"}")
        }
    }

    fun stop() {
        stopping = true
        close()
    }

    private fun close() {
        try { reservation?.close() } catch (_: Exception) { }
        reservation = null
    }

    @Suppress("DEPRECATION")
    private fun infoOf(r: WifiManager.LocalOnlyHotspotReservation): HotspotNetInfo? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val c = r.softApConfiguration
                var ssid = c.ssid
                if (ssid.isNullOrEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    ssid = c.wifiSsid?.toString()?.trim('"')
                }
                if (ssid.isNullOrEmpty()) return null
                val sec = when (c.securityType) {
                    SoftApConfiguration.SECURITY_TYPE_OPEN -> "open"
                    SoftApConfiguration.SECURITY_TYPE_WPA3_SAE -> "wpa3"
                    else -> "wpa2" // WPA2_PSK dan WPA3_SAE_TRANSITION (transisi menerima WPA2)
                }
                HotspotNetInfo(ssid, c.passphrase.orEmpty(), sec, null)
            } else {
                val c = r.wifiConfiguration ?: return null
                val ssid = c.SSID?.trim('"') ?: return null
                HotspotNetInfo(ssid, c.preSharedKey?.trim('"').orEmpty(), "wpa2", null)
            }
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        /**
         * Alamat IPv4 antarmuka hotspot milik perangkat ini (mis. 192.168.x.1). Antarmuka AP bernama ap0/swlan0/wlan1+;
         * wlan0 (Wi-Fi klien) dipakai paling akhir. Null bila belum terbaca: klien memakai gateway-nya sendiri.
         */
        fun detectHostIp(): String? {
            val found = ArrayList<Pair<Int, String>>()
            try {
                val ifs = NetworkInterface.getNetworkInterfaces() ?: return null
                for (ni in ifs) {
                    if (!ni.isUp || ni.isLoopback) continue
                    val n = ni.name.lowercase()
                    val rank = when {
                        n.startsWith("ap") || n.startsWith("swlan") -> 0
                        n.startsWith("wlan") && n != "wlan0" -> 1
                        n == "wlan0" -> 3
                        else -> continue
                    }
                    for (ia in ni.inetAddresses) {
                        if (ia is Inet4Address && ia.isSiteLocalAddress) {
                            val ip = ia.hostAddress ?: continue
                            found += (if (ip.endsWith(".1")) rank else rank + 1) to ip
                        }
                    }
                }
            } catch (_: Exception) { }
            return found.minByOrNull { it.first }?.second
        }
    }
}

/**
 * Sisi klien: menyambung ke Wi-Fi hotspot Host dari data QR.
 *  - Android 10+ : [WifiNetworkSpecifier] + requestNetwork. Sistem menampilkan dialog persetujuan koneksi Wi-Fi;
 *                  jaringan ini TIDAK menggantikan jaringan seluler/default, jadi aplikasi lain tetap normal.
 *  - Android 8-9 : WifiManager.addNetwork/enableNetwork (API lama, satu-satunya jalan di versi itu).
 * Soket interkom diikat ke [network] ini (Network.socketFactory), sehingga lalu lintas antar-perangkat TIDAK pernah
 * lewat data seluler.
 */
class HotspotClientWifi(context: Context) {
    interface Callback {
        fun onReady(network: Network)
        fun onLost()
        fun onFailed(message: String)
    }

    private val appContext = context.applicationContext
    private val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val wifi = appContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val handler = Handler(Looper.getMainLooper())
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var legacyNetId = -1
    private var ssidQuoted = ""

    @Volatile var network: Network? = null
        private set

    /** Gateway jaringan hotspot saat ini = alamat Host. */
    fun gateway(): String? = network?.let { gatewayOf(cm.getLinkProperties(it)) }

    @Suppress("DEPRECATION")
    fun connect(p: HsPairing, cb: Callback) {
        disconnect()
        ssidQuoted = "\"${p.ssid}\""
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val b = WifiNetworkSpecifier.Builder().setSsid(p.ssid)
            when (p.security) {
                "open" -> Unit
                "wpa3" -> b.setWpa3Passphrase(p.password)
                else -> b.setWpa2Passphrase(p.password)
            }
            val req = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) // hotspot lokal memang tanpa internet
                .setNetworkSpecifier(b.build())
                .build()
            val nc = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(n: Network) { network = n; cb.onReady(n) }
                override fun onLost(n: Network) { if (network == n) network = null; cb.onLost() }
                override fun onUnavailable() {
                    cb.onFailed("Koneksi Wi-Fi hotspot dibatalkan atau tidak ditemukan (periksa persetujuan Wi-Fi dan jarak ke Host).")
                }
            }
            callback = nc
            try {
                cm.requestNetwork(req, nc, handler, REQUEST_TIMEOUT_MS)
            } catch (e: SecurityException) {
                cb.onFailed("Izin jaringan Wi-Fi belum diberikan.")
            } catch (e: RuntimeException) {
                cb.onFailed("Tidak bisa meminta jaringan Wi-Fi: ${e.message}")
            }
        } else {
            connectLegacy(p, cb)
        }
    }

    @Suppress("DEPRECATION")
    private fun connectLegacy(p: HsPairing, cb: Callback) {
        try {
            if (!wifi.isWifiEnabled) wifi.isWifiEnabled = true
            val cfg = WifiConfiguration().apply {
                SSID = ssidQuoted
                if (p.security == "open") allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE)
                else preSharedKey = "\"${p.password}\""
            }
            val id = wifi.addNetwork(cfg)
            if (id == -1) { cb.onFailed("Android menolak konfigurasi Wi-Fi hotspot."); return }
            legacyNetId = id
            val req = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
            val nc = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(n: Network) {
                    val cur = wifi.connectionInfo?.ssid
                    if (cur == ssidQuoted) { network = n; cb.onReady(n) }
                }
                override fun onLost(n: Network) { if (network == n) { network = null; cb.onLost() } }
            }
            callback = nc
            cm.registerNetworkCallback(req, nc, handler)
            wifi.disconnect()
            wifi.enableNetwork(id, true)
            wifi.reconnect()
            handler.postDelayed({
                if (network == null) cb.onFailed("Tidak bisa tersambung ke Wi-Fi hotspot Host.")
            }, REQUEST_TIMEOUT_MS.toLong())
        } catch (e: SecurityException) {
            cb.onFailed("Izin Wi-Fi belum diberikan.")
        } catch (e: RuntimeException) {
            cb.onFailed("Gagal menyambung Wi-Fi: ${e.message}")
        }
    }

    @Suppress("DEPRECATION")
    fun disconnect() {
        handler.removeCallbacksAndMessages(null)
        callback?.let { try { cm.unregisterNetworkCallback(it) } catch (_: Exception) { } }
        callback = null
        network = null
        if (legacyNetId != -1) {
            try { wifi.removeNetwork(legacyNetId) } catch (_: Exception) { }
            legacyNetId = -1
        }
    }

    private fun gatewayOf(lp: LinkProperties?): String? {
        lp ?: return null
        lp.routes.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway?.hostAddress?.let { return it }
        lp.routes.firstOrNull { it.gateway is Inet4Address && !it.gateway!!.isAnyLocalAddress }?.gateway?.hostAddress?.let { return it }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            lp.dhcpServerAddress?.hostAddress?.let { return it }
        }
        // Cadangan terakhir: alamat .1 dari subnet kita (pola umum hotspot lokal Android)
        val mine = lp.linkAddresses.map { it.address }.filterIsInstance<Inet4Address>().firstOrNull() ?: return null
        val o = mine.address
        return "${o[0].toInt() and 0xFF}.${o[1].toInt() and 0xFF}.${o[2].toInt() and 0xFF}.1"
    }

    private companion object {
        const val REQUEST_TIMEOUT_MS = 60_000
    }
}
