package com.turing.rider.customtrip

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.turing.rider.R
import com.turing.rider.databinding.ActivityMapPickBinding
import com.turing.rider.location.LocationHub
import com.turing.rider.navigation.NominatimClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint

/** Pilih satu titik di peta: titik yang dipilih = pusat peta (penanda tetap di tengah layar). */
class MapPickActivity : AppCompatActivity() {

    private lateinit var b: ActivityMapPickBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        b = ActivityMapPickBinding.inflate(layoutInflater)
        setContentView(b.root)
        ViewCompat.setOnApplyWindowInsetsListener(b.pickRoot) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
        b.toolbar.setNavigationOnClickListener { finish() }

        b.mapPick.setTileSource(TileSourceFactory.MAPNIK)
        b.mapPick.setMultiTouchControls(true)
        val here = LocationHub.state.value.radarFix
        val lat = intent.getDoubleExtra(EXTRA_LAT, Double.NaN)
        val lon = intent.getDoubleExtra(EXTRA_LON, Double.NaN)
        when {
            !lat.isNaN() && !lon.isNaN() -> { b.mapPick.controller.setZoom(13.0); b.mapPick.controller.setCenter(GeoPoint(lat, lon)) }
            here != null -> { b.mapPick.controller.setZoom(13.0); b.mapPick.controller.setCenter(GeoPoint(here.latitude, here.longitude)) }
            else -> { b.mapPick.controller.setZoom(5.0); b.mapPick.controller.setCenter(GeoPoint(-2.5, 118.0)) } // Indonesia
        }
        b.btnPickConfirm.setOnClickListener { confirm() }
    }

    private fun confirm() {
        val c = b.mapPick.mapCenter
        val gp = GeoPoint(c.latitude, c.longitude)
        b.btnPickConfirm.isEnabled = false
        b.btnPickConfirm.setText(R.string.map_pick_resolving)
        lifecycleScope.launch {
            val name = withContext(Dispatchers.IO) { try { NominatimClient.reverse(gp) } catch (_: Exception) { null } }
            setResult(
                RESULT_OK,
                Intent().putExtra(EXTRA_LAT, gp.latitude).putExtra(EXTRA_LON, gp.longitude).putExtra(EXTRA_NAME, name.orEmpty())
            )
            finish()
        }
    }

    override fun onResume() { super.onResume(); b.mapPick.onResume() }
    override fun onPause() { b.mapPick.onPause(); super.onPause() }

    companion object {
        const val EXTRA_LAT = "lat"
        const val EXTRA_LON = "lon"
        const val EXTRA_NAME = "name"
    }
}
