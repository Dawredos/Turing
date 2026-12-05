package com.turing.rider.social

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Shader
import android.net.Uri
import android.util.Base64
import android.widget.ImageView
import java.io.ByteArrayOutputStream

/** Foto profil kecil: dipilih dari galeri, diperkecil jadi 96 px (kotak, di-crop tengah), disimpan sebagai Base64. */
object Avatar {
    private const val SIZE = 96
    private const val OUT = 192

    /** @return Base64 JPEG (~3-6 KB) atau null jika gambar tidak bisa dibaca. */
    fun encode(ctx: Context, uri: Uri): String? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= SIZE * 2 && bounds.outHeight / (sample * 2) >= SIZE * 2) sample *= 2
        val src = ctx.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return null
        val side = minOf(src.width, src.height)
        val square = Bitmap.createBitmap(src, (src.width - side) / 2, (src.height - side) / 2, side, side)
        val small = Bitmap.createScaledBitmap(square, SIZE, SIZE, true)
        val out = ByteArrayOutputStream()
        small.compress(Bitmap.CompressFormat.JPEG, 72, out)
        Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    } catch (e: Exception) {
        null
    }

    /** Pasang avatar bulat: foto jika ada, kalau tidak huruf pertama nama di atas warna rider. */
    fun bind(view: ImageView, b64: String, name: String, color: Int) {
        view.setImageBitmap(render(b64, name, color))
    }

    private fun render(b64: String, name: String, color: Int): Bitmap {
        val out = Bitmap.createBitmap(OUT, OUT, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val photo = if (b64.isBlank()) null else try {
            val raw = Base64.decode(b64, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(raw, 0, raw.size)
        } catch (e: Exception) {
            null
        }
        val r = OUT / 2f
        if (photo != null) {
            val scaled = Bitmap.createScaledBitmap(photo, OUT, OUT, true)
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.shader = BitmapShader(scaled, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            c.drawCircle(r, r, r, p)
        } else {
            val bg = Paint(Paint.ANTI_ALIAS_FLAG)
            bg.color = if (color != 0) color else Color.parseColor("#455A64")
            c.drawCircle(r, r, r, bg)
            val tp = Paint(Paint.ANTI_ALIAS_FLAG)
            tp.color = Color.WHITE
            tp.textSize = OUT * 0.5f
            tp.isFakeBoldText = true
            tp.textAlign = Paint.Align.CENTER
            val letter = name.trim().firstOrNull()?.uppercase() ?: "?"
            c.drawText(letter, r, r - (tp.descent() + tp.ascent()) / 2f, tp)
        }
        return out
    }
}
