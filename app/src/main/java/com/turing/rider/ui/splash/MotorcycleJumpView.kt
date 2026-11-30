package com.turing.rider.ui.splash

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.turing.rider.R
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin

/**
 * Animasi rider + motor melompati celah lewat dua jalur melengkung (Canvas, tanpa aset gambar).
 *
 * [progress] 0..1 dikendalikan dari luar (SplashActivity) supaya sinkron dengan angka 0%-100%:
 *   0.00-0.10  melaju di tanah
 *   0.10-0.28  naik jalur lompatan melengkung
 *   0.28-0.72  melayang di udara (parabola)
 *   0.72-0.84  mendarat di jalur turun melengkung
 *   0.84-1.00  melaju keluar dan melewati bendera finis
 */
class MotorcycleJumpView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var progress: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            invalidate()
        }

    private val cPrimary = ContextCompat.getColor(context, R.color.turing_primary)
    private val cDark = ContextCompat.getColor(context, R.color.turing_dark)
    private val cAccent = ContextCompat.getColor(context, R.color.turing_accent)
    private val cContainer = ContextCompat.getColor(context, R.color.turing_primary_container)
    private val cOutline = ContextCompat.getColor(context, R.color.turing_outline)
    private val cTire = 0xFF1F2937.toInt()

    private val dp = resources.displayMetrics.density

    private val groundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = cOutline; style = Paint.Style.STROKE; strokeWidth = 3f * dp; strokeCap = Paint.Cap.ROUND
    }
    private val rampFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = cContainer; style = Paint.Style.FILL }
    private val rampStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = cPrimary; style = Paint.Style.STROKE; strokeWidth = 3f * dp
        strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
    }
    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = cAccent; style = Paint.Style.STROKE; strokeWidth = 2.5f * dp; strokeCap = Paint.Cap.ROUND
        pathEffect = DashPathEffect(floatArrayOf(6f * dp, 8f * dp), 0f); alpha = 150
    }
    private val cloudPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = cContainer; alpha = 140 }
    private val flagPole = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = cDark; style = Paint.Style.STROKE; strokeWidth = 2f * dp; strokeCap = Paint.Cap.ROUND
    }
    private val flagFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = cPrimary; style = Paint.Style.FILL }

    // Cat untuk motor & rider: ukuran dalam "unit roda" karena canvas di-scale saat menggambar
    private val tirePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = cTire; style = Paint.Style.STROKE; strokeWidth = 0.34f; strokeCap = Paint.Cap.ROUND
    }
    private val spokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = cOutline; style = Paint.Style.STROKE; strokeWidth = 0.1f; strokeCap = Paint.Cap.ROUND
    }
    private val frameGreen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = cPrimary; style = Paint.Style.STROKE; strokeWidth = 0.34f
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val fillGreen = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = cPrimary; style = Paint.Style.FILL }
    private val fillDark = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = cDark; style = Paint.Style.FILL }
    private val fillGray = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF4B5563.toInt(); style = Paint.Style.FILL }
    private val lightFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFDE68A.toInt(); style = Paint.Style.FILL }
    private val visorFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = cContainer; style = Paint.Style.FILL }
    private val seatStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = cDark; style = Paint.Style.STROKE; strokeWidth = 0.4f; strokeCap = Paint.Cap.ROUND
    }
    private val exhaustStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF6B7280.toInt(); style = Paint.Style.STROKE; strokeWidth = 0.28f; strokeCap = Paint.Cap.ROUND
    }
    private val torsoStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = cDark; style = Paint.Style.STROKE; strokeWidth = 0.78f; strokeCap = Paint.Cap.ROUND
    }
    private val limbStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = cDark; style = Paint.Style.STROKE; strokeWidth = 0.38f
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }

    // ---- Efek modern: gunung paralaks, garis kecepatan, jejak neon, asap/percikan, sorot lampu ----
    private val cNeon = 0xFF34D399.toInt()
    private val cNeonCore = 0xFFD1FAE5.toInt()
    private val cSmoke = 0xFF9CA3AF.toInt()
    private val cSpark = 0xFFFBBF24.toInt()
    private val cSparkHot = 0xFFFFF7ED.toInt()

    private class Ridge(val path: Path, val paint: Paint, val speed: Float)

    private val ridges = ArrayList<Ridge>(3)
    private val speedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = cAccent; style = Paint.Style.STROKE; strokeWidth = 1.6f * dp; strokeCap = Paint.Cap.ROUND
    }
    private val speedX = floatArrayOf(0.07f, 0.23f, 0.41f, 0.58f, 0.76f, 0.91f, 0.33f, 0.66f)
    private val speedY = floatArrayOf(0.30f, 0.38f, 0.46f, 0.52f, 0.58f, 0.66f, 0.72f, 0.34f)

    private val neonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val particlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val histX = FloatArray(TRAIL_N + 1)
    private val histY = FloatArray(TRAIL_N + 1)
    private var ax = 0f
    private var ay = 0f

    // Sorot lampu: digambar di ruang lokal motor (satuan roda) sehingga ikut berputar dengan poseAngle
    private val beamPath = Path()
    private val beamRect = RectF(LAMP_X - BEAM_LEN, LAMP_Y - BEAM_LEN, LAMP_X + BEAM_LEN, LAMP_Y + BEAM_LEN)
    private val beamPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(
            LAMP_X, LAMP_Y, BEAM_LEN,
            intArrayOf(0xB8FDE68A.toInt(), 0x59FDE68A.toInt(), 0x00FDE68A.toInt()),
            floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP
        )
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(
            LAMP_X, LAMP_Y, 1.5f,
            intArrayOf(0xE6FFF7C2.toInt(), 0x00FFF7C2.toInt()), null, Shader.TileMode.CLAMP
        )
    }

    init {
        beamPath.moveTo(LAMP_X, LAMP_Y)
        beamPath.arcTo(beamRect, -8f, 30f) // kerucut sedikit menunduk ke depan
        beamPath.close()
    }

    // Geometri (dihitung ulang saat ukuran berubah)
    private var groundY = 0f
    private var unit = 1f
    private var xStart = 0f
    private var x0 = 0f          // awal jalur naik (di tanah)
    private var x1 = 0f          // bibir jalur lompatan
    private var y1 = 0f
    private var x2 = 0f          // puncak jalur pendaratan
    private var y2 = 0f
    private var x3 = 0f          // akhir jalur pendaratan (di tanah)
    private var xEnd = 0f
    private var rampH = 0f
    private var landH = 0f
    private var ctrl1x = 0f      // titik kontrol bezier jalur naik (di tanah)
    private var ctrl2x = 0f      // titik kontrol bezier jalur turun (di tanah)
    private var arcH = 0f        // tinggi lengkung parabola dari garis lurus bibir -> pendaratan

    private val rampUp = Path()
    private val rampDown = Path()
    private val trail = Path()
    private val body = Path()
    private val rect = RectF()

    // Hasil poseAt()
    private var poseX = 0f
    private var poseY = 0f
    private var poseAngle = 0f

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val wf = w.toFloat()
        val hf = h.toFloat()
        groundY = hf * 0.82f
        unit = min(hf * 0.056f, wf * 0.036f)

        xStart = wf * 0.02f
        x0 = wf * 0.16f
        x1 = wf * 0.32f
        x2 = wf * 0.68f
        x3 = wf * 0.84f
        xEnd = wf * 0.97f

        rampH = hf * 0.15f
        landH = hf * 0.07f
        y1 = groundY - rampH
        y2 = groundY - landH

        // Jalur naik: bezier kuadrat; sudut bibir ±34 derajat (kemiringan 1 : 1,5)
        ctrl1x = x1 - rampH * 1.5f
        val lipSlope = 1f / 1.5f

        // Parabola lompatan: sudut masuk = sudut bibir supaya rotasi motor mulus
        val dxF = x2 - x1
        val dyChord = y2 - y1
        arcH = (dyChord + lipSlope * dxF) / 4f
        // Sudut keluar parabola -> arah awal jalur pendaratan
        val exitDy = dyChord + 4f * arcH
        ctrl2x = x2 + (landH / exitDy) * dxF

        rampUp.reset()
        rampUp.moveTo(x0, groundY)
        rampUp.quadTo(ctrl1x, groundY, x1, y1)
        rampUp.lineTo(x1, groundY)
        rampUp.close()

        rampDown.reset()
        rampDown.moveTo(x2, y2)
        rampDown.quadTo(ctrl2x, groundY, x3, groundY)
        rampDown.lineTo(x2, groundY)
        rampDown.close()

        // Garis putus-putus lintasan lompatan
        trail.reset()
        trail.moveTo(x1, y1)
        val steps = 28
        for (i in 1..steps) {
            val u = i / steps.toFloat()
            trail.lineTo(flightX(u), flightY(u))
        }

        buildRidges(wf)
    }

    /** Tiga lapis siluet gunung; periodik sepanjang lebar view sehingga bisa digulung mulus (paralaks). */
    private fun buildRidges(w: Float) {
        ridges.clear()
        val h = height.toFloat()
        //            tinggi     k1 k2 fase  warna        kecepatan paralaks
        addRidge(w, 0.30f * h, 2, 5, 0.0f, 0xFFE3F5EC.toInt(), 0.05f)
        addRidge(w, 0.22f * h, 3, 7, 1.7f, 0xFFC8EBDA.toInt(), 0.11f)
        addRidge(w, 0.14f * h, 4, 9, 3.1f, 0xFFA5DDC1.toInt(), 0.20f)
    }

    private fun addRidge(w: Float, amp: Float, k1: Int, k2: Int, phase: Float, color: Int, speed: Float) {
        val path = Path()
        val steps = 120
        path.moveTo(0f, groundY)
        for (i in 0..steps) {
            val x = w * i / steps
            val t = (2.0 * Math.PI * x / w).toFloat()
            val a = 1f - abs(sin(k1 * t + phase))          // puncak runcing
            val b = 1f - abs(sin(k2 * t + phase * 0.5f))
            path.lineTo(x, groundY - amp * (0.25f + 0.75f * (0.62f * a + 0.38f * b)))
        }
        path.lineTo(w, groundY)
        path.close()
        ridges += Ridge(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; style = Paint.Style.FILL }, speed)
    }

    private fun flightX(u: Float) = x1 + (x2 - x1) * u
    private fun flightY(u: Float) = y1 + (y2 - y1) * u - 4f * arcH * u * (1f - u)

    /** Isi poseX/poseY/poseAngle (derajat, searah jarum jam positif) untuk progres [p]. */
    private fun poseAt(p: Float) {
        when {
            p < 0.10f -> {
                val u = p / 0.10f
                poseX = xStart + (x0 - xStart) * u
                poseY = groundY
                poseAngle = 0f
            }
            p < 0.28f -> {
                val u = (p - 0.10f) / 0.18f
                val v = 1f - u
                poseX = v * v * x0 + 2f * v * u * ctrl1x + u * u * x1
                poseY = v * v * groundY + 2f * v * u * groundY + u * u * y1
                val dx = 2f * v * (ctrl1x - x0) + 2f * u * (x1 - ctrl1x)
                val dy = 2f * v * 0f + 2f * u * (y1 - groundY)
                poseAngle = Math.toDegrees(atan2(dy, dx).toDouble()).toFloat()
            }
            p < 0.72f -> {
                val u = (p - 0.28f) / 0.44f
                poseX = flightX(u)
                poseY = flightY(u)
                val dx = x2 - x1
                val dy = (y2 - y1) - 4f * arcH * (1f - 2f * u)
                poseAngle = Math.toDegrees(atan2(dy, dx).toDouble()).toFloat()
            }
            p < 0.84f -> {
                val u = (p - 0.72f) / 0.12f
                val v = 1f - u
                poseX = v * v * x2 + 2f * v * u * ctrl2x + u * u * x3
                poseY = v * v * y2 + 2f * v * u * groundY + u * u * groundY
                val dx = 2f * v * (ctrl2x - x2) + 2f * u * (x3 - ctrl2x)
                val dy = 2f * v * (groundY - y2) + 2f * u * 0f
                poseAngle = Math.toDegrees(atan2(dy, dx).toDouble()).toFloat()
            }
            else -> {
                val u = (p - 0.84f) / 0.16f
                poseX = x3 + (xEnd - x3) * u
                poseY = groundY
                poseAngle = 0f
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width == 0 || height == 0) return
        val w = width.toFloat()
        val h = height.toFloat()

        drawClouds(canvas, w, h)
        drawRidges(canvas, w)
        drawSpeedLines(canvas, w)

        // Tanah
        canvas.drawLine(w * 0.01f, groundY, w * 0.99f, groundY, groundPaint)

        // Jalur melengkung
        canvas.drawPath(rampUp, rampFill)
        canvas.drawPath(rampUp, rampStroke)
        canvas.drawPath(rampDown, rampFill)
        canvas.drawPath(rampDown, rampStroke)

        // Lintasan lompatan
        canvas.drawPath(trail, trailPaint)

        // Bendera finis
        val fx = w * 0.93f
        canvas.drawLine(fx, groundY, fx, groundY - unit * 4.2f, flagPole)
        body.rewind()
        body.moveTo(fx, groundY - unit * 4.2f)
        body.lineTo(fx + unit * 2.2f, groundY - unit * 3.5f)
        body.lineTo(fx, groundY - unit * 2.8f)
        body.close()
        canvas.drawPath(body, flagFill)

        // Jejak neon, asap & percikan (di belakang motor)
        drawRearEffects(canvas)

        // Motor + rider (poseAt harus dipanggil terakhir: efek di atas memakai poseAt untuk progres lampau)
        poseAt(progress)
        canvas.save()
        canvas.translate(poseX, poseY)
        canvas.rotate(poseAngle)
        canvas.scale(unit, unit)
        canvas.drawPath(beamPath, beamPaint)                    // sorot lampu ikut berputar
        canvas.drawCircle(LAMP_X, LAMP_Y, 1.5f, glowPaint)
        drawBike(canvas, progress * 1440f)
        canvas.restore()
    }

    private fun drawRidges(canvas: Canvas, w: Float) {
        for (r in ridges) {
            val off = -(progress * r.speed * w) % w // (-w, 0]
            canvas.save()
            canvas.translate(off, 0f)
            canvas.drawPath(r.path, r.paint)
            canvas.translate(w, 0f)
            canvas.drawPath(r.path, r.paint)
            canvas.restore()
        }
    }

    private fun drawSpeedLines(canvas: Canvas, w: Float) {
        val k = sin(Math.PI * progress).toFloat() // makin kencang di tengah animasi
        speedPaint.alpha = (30 + 60 * k).toInt()
        for (i in speedX.indices) {
            val x = (((speedX[i] - progress * (1.6f + 0.5f * (i % 3))) % 1f) + 1f) % 1f * w
            val len = w * (0.07f + 0.02f * (i % 4)) * (0.6f + 0.8f * k)
            val y = height * speedY[i]
            canvas.drawLine(x, y, x + len, y, speedPaint)
        }
    }

    /** Titik lokal motor ([lx], [ly], satuan roda) pada progres [p] -> koordinat layar di [ax]/[ay]. */
    private fun anchorAt(p: Float, lx: Float, ly: Float) {
        poseAt(p)
        val r = Math.toRadians(poseAngle.toDouble())
        val c = cos(r).toFloat()
        val s = sin(r).toFloat()
        ax = poseX + unit * (lx * c - ly * s)
        ay = poseY + unit * (lx * s + ly * c)
    }

    private fun fract(x: Float) = x - floor(x)

    /** Semua efek dihitung dari riwayat progres (deterministik, tanpa timer/alokasi) sehingga tetap sinkron dengan [progress]. */
    private fun drawRearEffects(canvas: Canvas) {
        // Jejak neon di belakang roda belakang: tiga lapis garis (glow luar, glow dalam, inti terang)
        var n = 0
        for (k in 0..TRAIL_N) {
            val p = progress - k * TRAIL_STEP
            if (p < 0f) break
            anchorAt(p, REAR_X, REAR_Y)
            histX[k] = ax
            histY[k] = ay
            n++
        }
        for (k in 1 until n) {
            val f = 1f - k / TRAIL_N.toFloat()
            neonPaint.color = cNeon
            neonPaint.alpha = (50 * f).toInt()
            neonPaint.strokeWidth = 8f * dp * f
            canvas.drawLine(histX[k - 1], histY[k - 1], histX[k], histY[k], neonPaint)
            neonPaint.alpha = (130 * f).toInt()
            neonPaint.strokeWidth = 4f * dp * f
            canvas.drawLine(histX[k - 1], histY[k - 1], histX[k], histY[k], neonPaint)
            neonPaint.color = cNeonCore
            neonPaint.alpha = (235 * f).toInt()
            neonPaint.strokeWidth = 1.6f * dp * f
            canvas.drawLine(histX[k - 1], histY[k - 1], histX[k], histY[k], neonPaint)
        }

        // Asap knalpot: membesar, naik, dan memudar
        particlePaint.color = cSmoke
        for (j in SMOKE_N - 1 downTo 0) {
            val a = j / SMOKE_N.toFloat()
            val p = progress - a * SMOKE_SPAN
            if (p < 0f) continue
            anchorAt(p, EXH_X, EXH_Y)
            particlePaint.alpha = ((1f - a) * (1f - a) * 120f).toInt()
            canvas.drawCircle(ax - a * unit * 1.2f, ay - a * unit * 2.4f, unit * (0.2f + 0.85f * a), particlePaint)
        }

        // Percikan api: acak semu per indeks, jatuh melengkung
        for (j in 0 until SPARK_N) {
            val a = j / SPARK_N.toFloat()
            val p = progress - a * SPARK_SPAN
            if (p < 0f) continue
            val r1 = fract(sin(j * 12.9898f) * 43758.547f)
            val r2 = fract(sin(j * 78.233f) * 12345.679f)
            anchorAt(p, EXH_X, EXH_Y)
            particlePaint.color = if (j % 2 == 0) cSpark else cSparkHot
            particlePaint.alpha = ((1f - a) * 255f).toInt()
            canvas.drawCircle(
                ax - a * unit * (1.5f + 2.5f * r1),
                ay + (r2 - 0.5f) * unit * 0.8f + a * a * unit * 2.5f,
                unit * (0.05f + 0.12f * (1f - a)),
                particlePaint
            )
        }
    }

    private fun drawClouds(canvas: Canvas, w: Float, h: Float) {
        fun cloud(cx: Float, cy: Float, s: Float) {
            canvas.drawCircle(cx, cy, 9f * dp * s, cloudPaint)
            canvas.drawCircle(cx + 11f * dp * s, cy + 3f * dp * s, 7f * dp * s, cloudPaint)
            canvas.drawCircle(cx - 11f * dp * s, cy + 3f * dp * s, 6f * dp * s, cloudPaint)
        }
        cloud(w * 0.20f, h * 0.18f, 1f)
        cloud(w * 0.58f, h * 0.10f, 0.8f)
        cloud(w * 0.86f, h * 0.24f, 0.9f)
    }

    /** Gambar motor + rider dengan titik asal di tengah antara dua roda, pada garis tanah. Satuan = radius roda. */
    private fun drawBike(canvas: Canvas, wheelAngle: Float) {
        // Knalpot & mesin (di belakang)
        canvas.drawLine(-0.5f, -0.9f, -2.5f, -1.35f, exhaustStroke)
        rect.set(-0.8f, -1.8f, 0.6f, -0.7f)
        canvas.drawRoundRect(rect, 0.3f, 0.3f, fillGray)

        // Roda
        drawWheel(canvas, -2.1f, -1f, wheelAngle)
        drawWheel(canvas, 2.1f, -1f, wheelAngle)

        // Rangka
        body.rewind()
        body.moveTo(-2.1f, -1f)
        body.lineTo(-0.9f, -2.0f)
        body.lineTo(0.2f, -2.0f)
        body.lineTo(1.5f, -1.95f)
        body.lineTo(2.1f, -1f)
        canvas.drawPath(body, frameGreen)
        canvas.drawLine(-2.1f, -1f, -0.2f, -1.1f, frameGreen)

        // Tangki, jok, lampu depan
        rect.set(-0.4f, -2.8f, 1.1f, -1.95f)
        canvas.drawRoundRect(rect, 0.35f, 0.35f, fillGreen)
        canvas.drawLine(-1.8f, -2.15f, -0.4f, -2.15f, seatStroke)
        canvas.drawCircle(2.0f, -2.25f, 0.3f, lightFill)
        canvas.drawLine(1.5f, -1.95f, 1.2f, -2.75f, frameGreen) // stang

        // Rider
        canvas.drawLine(-0.9f, -2.4f, 0.25f, -3.8f, torsoStroke)           // badan
        body.rewind()
        body.moveTo(-0.9f, -2.4f)
        body.lineTo(0.0f, -1.6f)
        body.lineTo(-0.2f, -0.9f)
        canvas.drawPath(body, limbStroke)                                    // kaki
        canvas.drawLine(0.2f, -3.5f, 1.25f, -2.8f, limbStroke)              // lengan ke stang
        canvas.drawCircle(0.55f, -4.35f, 0.58f, fillDark)                   // helm
        rect.set(0.55f, -4.55f, 1.15f, -4.2f)
        canvas.drawRoundRect(rect, 0.15f, 0.15f, visorFill)                 // kaca helm
    }

    private fun drawWheel(canvas: Canvas, cx: Float, cy: Float, angleDeg: Float) {
        canvas.drawCircle(cx, cy, 0.95f, tirePaint)
        for (i in 0 until 3) {
            val a = Math.toRadians((angleDeg + i * 60f).toDouble())
            val dx = (cos(a) * 0.8).toFloat()
            val dy = (sin(a) * 0.8).toFloat()
            canvas.drawLine(cx - dx, cy - dy, cx + dx, cy + dy, spokePaint)
        }
        canvas.drawCircle(cx, cy, 0.14f, fillDark)
    }

    private companion object {
        // Koordinat lokal motor (satuan = radius roda)
        const val LAMP_X = 2.0f
        const val LAMP_Y = -2.25f
        const val BEAM_LEN = 8f
        const val REAR_X = -2.1f
        const val REAR_Y = -0.45f
        const val EXH_X = -2.5f
        const val EXH_Y = -1.35f

        // Riwayat progres untuk jejak & partikel
        const val TRAIL_N = 16
        const val TRAIL_STEP = 0.005f
        const val SMOKE_N = 10
        const val SMOKE_SPAN = 0.05f
        const val SPARK_N = 10
        const val SPARK_SPAN = 0.03f
    }
}
