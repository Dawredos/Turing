package com.turing.rider.ui.poster

import android.Manifest
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.turing.rider.R
import com.turing.rider.customtrip.CustomTrip
import com.turing.rider.customtrip.CustomTripStore
import com.turing.rider.customtrip.TripExtras
import com.turing.rider.customtrip.toEntity
import com.turing.rider.data.TripEntity
import com.turing.rider.data.TuringDatabase
import com.turing.rider.databinding.ActivityTripPosterBinding
import com.turing.rider.radar.RiderProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/** Editor template perjalanan: foto latar + rute + detail + watermark, lalu simpan atau bagikan sebagai gambar. */
class TripPosterActivity : AppCompatActivity() {

    private lateinit var b: ActivityTripPosterBinding
    private var trip: TripEntity? = null
    private var extras: TripExtras? = null
    private lateinit var styleChips: List<com.google.android.material.chip.Chip>
    private var photo: Bitmap? = null
    private var current: Bitmap? = null
    private var renderJob: Job? = null

    private val pickPhoto = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) loadPhoto(uri)
    }
    private val storagePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) saveToGallery() else toast(R.string.poster_perm_denied)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        b = ActivityTripPosterBinding.inflate(layoutInflater)
        setContentView(b.root)
        ViewCompat.setOnApplyWindowInsetsListener(b.posterRoot) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
        b.toolbar.setNavigationOnClickListener { finish() }

        b.btnPhoto.setOnClickListener { pickPhoto.launch("image/*") }
        b.btnRemovePhoto.setOnClickListener { photo = null; render() }
        b.btnSave.setOnClickListener { onSave() }
        b.btnShare.setOnClickListener { share() }
        b.etTitle.doAfterTextChanged { render() }
        // Indeks chip = nomor gaya: 0..2 gaya lama, 3..19 gaya tambahan
        styleChips = listOf(
            b.chipStyle0, b.chipStyle1, b.chipStyle2, b.chipStyle3, b.chipStyle4, b.chipStyle5, b.chipStyle6, b.chipStyle7,
            b.chipStyle8, b.chipStyle9, b.chipStyle10, b.chipStyle11, b.chipStyle12, b.chipStyle13, b.chipStyle14,
            b.chipStyle15, b.chipStyle16, b.chipStyle17, b.chipStyle18, b.chipStyle19
        )
        (styleChips + listOf(
            b.chipSize45, b.chipSizeStory, b.chipRoute, b.chipDistance,
            b.chipDuration, b.chipMax, b.chipAvg, b.chipDate, b.chipDest, b.chipRider, b.chipStops
        )).forEach { it.setOnCheckedChangeListener { _, _ -> render() } }

        // Perjalanan kustom yang belum disimpan ke riwayat dibawa langsung lewat Intent
        val customRaw = intent.getStringExtra(EXTRA_CUSTOM_TRIP)
        if (customRaw != null) {
            val ct = CustomTrip.decode(customRaw)
            if (ct == null) { finish(); return }
            trip = ct.trip.toEntity()
            extras = ct.extras
            b.chipStops.isVisible = ct.extras.stops > 0
            b.tvNoRoute.isVisible = !PosterRenderer.hasRoute(trip!!)
            render()
            return
        }
        val id = intent.getLongExtra(EXTRA_TRIP_ID, 0L)
        lifecycleScope.launch {
            val t = withContext(Dispatchers.IO) { TuringDatabase.get(this@TripPosterActivity).tripDao().byId(id) }
            if (t == null) { finish(); return@launch }
            trip = t
            extras = CustomTripStore.load(applicationContext, id) // null untuk perjalanan GPS biasa
            b.chipStops.isVisible = (extras?.stops ?: 0) > 0
            b.tvNoRoute.isVisible = !PosterRenderer.hasRoute(t)
            render()
        }
    }

    private fun config() = PosterConfig(
        style = styleChips.indexOfFirst { it.isChecked }.coerceAtLeast(0),
        story = b.chipSizeStory.isChecked,
        title = b.etTitle.text?.toString().orEmpty(),
        showRoute = b.chipRoute.isChecked,
        showDistance = b.chipDistance.isChecked,
        showDuration = b.chipDuration.isChecked,
        showMax = b.chipMax.isChecked,
        showAvg = b.chipAvg.isChecked,
        showDate = b.chipDate.isChecked,
        showDest = b.chipDest.isChecked,
        showRider = b.chipRider.isChecked,
        showStops = b.chipStops.isChecked
    )

    private fun render() {
        val t = trip ?: return
        val cfg = config()
        val ph = photo
        val rider = RiderProfile.name.value
        val ex = extras
        renderJob?.cancel()
        renderJob = lifecycleScope.launch {
            val bmp = withContext(Dispatchers.Default) { PosterRenderer.render(applicationContext, t, cfg, ph, rider, ex) }
            current = bmp
            b.ivPreview.setImageBitmap(bmp)
        }
    }

    private fun loadPhoto(uri: Uri) {
        lifecycleScope.launch {
            val bm = withContext(Dispatchers.IO) { PosterPhoto.load(applicationContext, uri) }
            if (bm == null) { toast(R.string.poster_photo_failed); return@launch }
            photo = bm
            render()
        }
    }

    // ------------------------------------------------------------------ simpan & bagikan

    private fun onSave() {
        if (Build.VERSION.SDK_INT < 29 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else saveToGallery()
    }

    private fun saveToGallery() {
        val bmp = current ?: return
        val id = trip?.id ?: 0L
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) { writeToGallery(bmp, "MyTuring_$id.jpg") }
            toast(if (ok) R.string.poster_saved else R.string.poster_save_failed)
        }
    }

    @Suppress("DEPRECATION")
    private fun writeToGallery(bmp: Bitmap, name: String): Boolean = try {
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/MyTuring")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            if (uri == null) false else {
                contentResolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                contentResolver.update(uri, values, null, null)
                true
            }
        } else {
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "MyTuring")
            dir.mkdirs()
            val f = File(dir, name)
            FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            MediaScannerConnection.scanFile(this, arrayOf(f.absolutePath), arrayOf("image/jpeg"), null)
            true
        }
    } catch (e: Exception) {
        false
    }

    private fun share() {
        val bmp = current ?: return
        val id = trip?.id ?: 0L
        lifecycleScope.launch {
            val uri = withContext(Dispatchers.IO) {
                try {
                    val dir = File(cacheDir, "posters").apply { mkdirs() }
                    val f = File(dir, "MyTuring_$id.jpg")
                    FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
                    FileProvider.getUriForFile(this@TripPosterActivity, "$packageName.fileprovider", f)
                } catch (e: Exception) { null }
            }
            if (uri == null) { toast(R.string.poster_save_failed); return@launch }
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "image/jpeg"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(send, getString(R.string.poster_share)))
        }
    }

    private fun toast(res: Int) = Toast.makeText(applicationContext, res, Toast.LENGTH_SHORT).show()

    companion object {
        const val EXTRA_TRIP_ID = "trip_id"
        /** Perjalanan kustom yang belum disimpan (CustomTrip.encode()). */
        const val EXTRA_CUSTOM_TRIP = "custom_trip"
    }
}
