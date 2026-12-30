@file:Suppress("unused", "MemberVisibilityCanBePrivate")
package android.graphics

/*
 * Penyangga android.graphics berbasis Java2D, HANYA untuk alat uji di JVM (tools/poster-preview).
 * Mengimplementasikan subset API yang dipakai PosterStyles agar tata letak bisa dirender ke PNG dan diperiksa.
 * Tidak identik piksel-per-piksel dengan Android (metrik font & blur bayangan berbeda), tetapi cukup untuk memeriksa
 * komposisi, tumpang-tindih, dan pemotongan teks.
 */
import java.awt.AlphaComposite
import java.awt.BasicStroke
import java.awt.Font
import java.awt.Graphics2D
import java.awt.GradientPaint
import java.awt.LinearGradientPaint
import java.awt.RadialGradientPaint
import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.awt.geom.Arc2D
import java.awt.geom.Ellipse2D
import java.awt.geom.Line2D
import java.awt.geom.Path2D
import java.awt.geom.Rectangle2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage

object Color {
    const val BLACK = 0xFF000000.toInt(); const val WHITE = 0xFFFFFFFF.toInt(); const val GRAY = 0xFF888888.toInt()
    const val TRANSPARENT = 0
    const val RED = 0xFFFF0000.toInt(); const val GREEN = 0xFF00FF00.toInt(); const val BLUE = 0xFF0000FF.toInt()
    const val YELLOW = 0xFFFFFF00.toInt(); const val CYAN = 0xFF00FFFF.toInt(); const val MAGENTA = 0xFFFF00FF.toInt()
    fun alpha(c: Int) = c ushr 24
    fun red(c: Int) = (c shr 16) and 0xFF
    fun green(c: Int) = (c shr 8) and 0xFF
    fun blue(c: Int) = c and 0xFF
    fun argb(a: Int, r: Int, g: Int, b: Int) = (a shl 24) or (r shl 16) or (g shl 8) or b
    fun rgb(r: Int, g: Int, b: Int) = argb(255, r, g, b)
}

class RectF(@JvmField var left: Float = 0f, @JvmField var top: Float = 0f, @JvmField var right: Float = 0f, @JvmField var bottom: Float = 0f) {
    constructor(r: RectF) : this(r.left, r.top, r.right, r.bottom)
    fun width() = right - left
    fun height() = bottom - top
    fun centerX() = (left + right) / 2f
    fun centerY() = (top + bottom) / 2f
    fun inset(dx: Float, dy: Float) { left += dx; top += dy; right -= dx; bottom -= dy }
    fun offset(dx: Float, dy: Float) { left += dx; right += dx; top += dy; bottom += dy }
    fun set(l: Float, t: Float, r: Float, b: Float) { left = l; top = t; right = r; bottom = b }
}

class Rect(@JvmField var left: Int = 0, @JvmField var top: Int = 0, @JvmField var right: Int = 0, @JvmField var bottom: Int = 0) {
    fun width() = right - left
    fun height() = bottom - top
}

class Matrix {
    val at = AffineTransform()
    fun postScale(sx: Float, sy: Float) { at.preConcatenate(AffineTransform.getScaleInstance(sx.toDouble(), sy.toDouble())) }
    fun postTranslate(dx: Float, dy: Float) { at.preConcatenate(AffineTransform.getTranslateInstance(dx.toDouble(), dy.toDouble())) }
}

class Bitmap private constructor(val img: BufferedImage) {
    enum class Config { ARGB_8888, RGB_565 }
    val width get() = img.width
    val height get() = img.height
    companion object {
        @JvmStatic fun createBitmap(w: Int, h: Int, cfg: Config) = Bitmap(BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB))
        @JvmStatic fun wrap(i: BufferedImage) = Bitmap(i)
    }
}

class Typeface(val family: String, val style: Int) {
    companion object {
        const val NORMAL = 0; const val BOLD = 1; const val ITALIC = 2; const val BOLD_ITALIC = 3
        @JvmField val DEFAULT = Typeface("SansSerif", 0)
        @JvmField val DEFAULT_BOLD = Typeface("SansSerif", 1)
        @JvmField val SANS_SERIF = Typeface("SansSerif", 0)
        @JvmField val SERIF = Typeface("Serif", 0)
        @JvmField val MONOSPACE = Typeface("Monospaced", 0)
        @JvmStatic fun create(base: Typeface?, style: Int) = Typeface(base?.family ?: "SansSerif", style)
        @JvmStatic fun create(family: String?, style: Int) = Typeface(
            when (family) { "serif" -> "Serif"; "monospace" -> "Monospaced"; else -> "SansSerif" }, style)
    }
}

abstract class Shader {
    enum class TileMode { CLAMP, REPEAT, MIRROR }
    abstract fun toAwt(alpha: Int): java.awt.Paint
}

class LinearGradient : Shader {
    private val x0: Float; private val y0: Float; private val x1: Float; private val y1: Float
    private val colors: IntArray; private val pos: FloatArray?
    constructor(x0: Float, y0: Float, x1: Float, y1: Float, c0: Int, c1: Int, tm: Shader.TileMode) :
        this(x0, y0, x1, y1, intArrayOf(c0, c1), null, tm)
    constructor(x0: Float, y0: Float, x1: Float, y1: Float, colors: IntArray, pos: FloatArray?, tm: Shader.TileMode) : super() {
        this.x0 = x0; this.y0 = y0; this.x1 = x1; this.y1 = y1; this.colors = colors; this.pos = pos
    }
    override fun toAwt(alpha: Int): java.awt.Paint {
        val cs = colors.map { c -> java.awt.Color((c shr 16) and 255, (c shr 8) and 255, c and 255, (((c ushr 24) * alpha) / 255).coerceIn(0, 255)) }.toTypedArray()
        val p = pos ?: FloatArray(cs.size) { it.toFloat() / (cs.size - 1) }
        if (x0 == x1 && y0 == y1) return cs.last()
        // Java2D menuntut pecahan naik ketat
        val fixed = p.copyOf(); for (i in 1 until fixed.size) if (fixed[i] <= fixed[i - 1]) fixed[i] = fixed[i - 1] + 1e-4f
        return LinearGradientPaint(x0, y0, x1, y1, fixed, cs)
    }
}

class RadialGradient(private val cx: Float, private val cy: Float, private val r: Float, private val colors: IntArray,
                     private val pos: FloatArray?, tm: Shader.TileMode) : Shader() {
    override fun toAwt(alpha: Int): java.awt.Paint {
        val cs = colors.map { c -> java.awt.Color((c shr 16) and 255, (c shr 8) and 255, c and 255, (((c ushr 24) * alpha) / 255).coerceIn(0, 255)) }.toTypedArray()
        val p = pos ?: FloatArray(cs.size) { it.toFloat() / (cs.size - 1) }
        val fixed = p.copyOf(); for (i in 1 until fixed.size) if (fixed[i] <= fixed[i - 1]) fixed[i] = fixed[i - 1] + 1e-4f
        return RadialGradientPaint(cx, cy, r.coerceAtLeast(1f), fixed, cs)
    }
}

class DashPathEffect(val intervals: FloatArray, val phase: Float)

class Path {
    val p = Path2D.Float()
    fun moveTo(x: Float, y: Float) { p.moveTo(x.toDouble(), y.toDouble()) }
    fun lineTo(x: Float, y: Float) { if (p.currentPoint == null) p.moveTo(x.toDouble(), y.toDouble()) else p.lineTo(x.toDouble(), y.toDouble()) }
    fun quadTo(x1: Float, y1: Float, x2: Float, y2: Float) { p.quadTo(x1.toDouble(), y1.toDouble(), x2.toDouble(), y2.toDouble()) }
    fun cubicTo(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) { p.curveTo(x1.toDouble(), y1.toDouble(), x2.toDouble(), y2.toDouble(), x3.toDouble(), y3.toDouble()) }
    fun close() { p.closePath() }
    fun reset() { p.reset() }
    fun addRect(l: Float, t: Float, r: Float, b: Float, d: Direction) { p.append(Rectangle2D.Float(l, t, r - l, b - t), false) }
    fun addCircle(x: Float, y: Float, r: Float, d: Direction) { p.append(Ellipse2D.Float(x - r, y - r, 2 * r, 2 * r), false) }
    fun addRoundRect(r: RectF, rx: Float, ry: Float, d: Direction) { p.append(RoundRectangle2D.Float(r.left, r.top, r.width(), r.height(), rx * 2, ry * 2), false) }
    enum class Direction { CW, CCW }
}

class Paint(flags: Int = 0) {
    enum class Style { FILL, STROKE, FILL_AND_STROKE }
    enum class Cap { BUTT, ROUND, SQUARE }
    enum class Join { MITER, ROUND, BEVEL }
    enum class Align { LEFT, CENTER, RIGHT }
    companion object { const val ANTI_ALIAS_FLAG = 1; const val FILTER_BITMAP_FLAG = 2 }

    constructor() : this(0)
    var color: Int = Color.BLACK
    var alpha: Int
        get() = color ushr 24
        set(v) { color = (color and 0x00FFFFFF) or (v.coerceIn(0, 255) shl 24) }
    var style = Style.FILL
    var strokeWidth = 0f
    var strokeCap = Cap.BUTT
    var strokeJoin = Join.MITER
    var shader: Shader? = null
    var textSize = 16f
    var typeface: Typeface = Typeface.DEFAULT
    var textAlign = Align.LEFT
    var letterSpacing = 0f
    var isAntiAlias = true
    var pathEffect: DashPathEffect? = null
    var shadowR = 0f; var shadowDx = 0f; var shadowDy = 0f; var shadowColor = 0
    fun setShadowLayer(r: Float, dx: Float, dy: Float, c: Int) { shadowR = r; shadowDx = dx; shadowDy = dy; shadowColor = c }
    fun clearShadowLayer() { shadowR = 0f }

    internal fun font(): Font = Font(typeface.family, typeface.style, 1).deriveFont(textSize)
    fun measureText(s: String): Float {
        val g = scratch.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON)
        val w = g.getFontMetrics(font()).stringWidth(s).toFloat() * 1f
        g.dispose()
        return w + letterSpacing * textSize * s.length
    }
}
private val scratch = BufferedImage(4, 4, BufferedImage.TYPE_INT_ARGB)

class Canvas(private val bmp: Bitmap) {
    private val g: Graphics2D = bmp.img.createGraphics().also {
        it.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        it.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        it.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON)
        it.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
        it.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
    }
    private val stack = ArrayList<Pair<AffineTransform, java.awt.Shape?>>()
    val width get() = bmp.width
    val height get() = bmp.height

    fun save() { stack += g.transform to g.clip }
    fun restore() { val (t, c) = stack.removeAt(stack.size - 1); g.transform = t; g.clip = c }
    fun translate(dx: Float, dy: Float) { g.translate(dx.toDouble(), dy.toDouble()) }
    fun rotate(deg: Float, px: Float, py: Float) { g.rotate(Math.toRadians(deg.toDouble()), px.toDouble(), py.toDouble()) }
    fun rotate(deg: Float) { g.rotate(Math.toRadians(deg.toDouble())) }
    fun scale(sx: Float, sy: Float) { g.scale(sx.toDouble(), sy.toDouble()) }
    fun clipRect(l: Float, t: Float, r: Float, b: Float) { g.clip(Rectangle2D.Float(l, t, r - l, b - t)) }
    fun clipRect(r: RectF) = clipRect(r.left, r.top, r.right, r.bottom)
    fun clipPath(p: Path) { g.clip(p.p) }

    private fun awtColor(c: Int, a: Int = 255) = java.awt.Color((c shr 16) and 255, (c shr 8) and 255, c and 255, ((c ushr 24) * a / 255).coerceIn(0, 255))

    private fun applyPaint(p: Paint) {
        val sh = p.shader
        g.paint = if (sh != null) sh.toAwt(if (p.color ushr 24 == 0) 255 else (p.color ushr 24)) else awtColor(p.color)
        if (p.style != Paint.Style.FILL) {
            val cap = when (p.strokeCap) { Paint.Cap.ROUND -> BasicStroke.CAP_ROUND; Paint.Cap.SQUARE -> BasicStroke.CAP_SQUARE; else -> BasicStroke.CAP_BUTT }
            val join = when (p.strokeJoin) { Paint.Join.ROUND -> BasicStroke.JOIN_ROUND; Paint.Join.BEVEL -> BasicStroke.JOIN_BEVEL; else -> BasicStroke.JOIN_MITER }
            val d = p.pathEffect
            g.stroke = if (d != null) BasicStroke(p.strokeWidth.coerceAtLeast(0.01f), cap, join, 10f, d.intervals, d.phase)
                       else BasicStroke(p.strokeWidth.coerceAtLeast(0.01f), cap, join, 10f)
        }
    }

    private fun paintShape(s: java.awt.Shape, p: Paint) {
        if (p.shadowR > 0f) {
            val old = g.paint
            g.paint = awtColor(p.shadowColor)
            val t = g.transform; g.translate(p.shadowDx.toDouble(), p.shadowDy.toDouble())
            if (p.style == Paint.Style.FILL) g.fill(s) else { applyShadowStroke(p); g.draw(s) }
            g.transform = t; g.paint = old
        }
        applyPaint(p)
        when (p.style) {
            Paint.Style.FILL -> g.fill(s)
            Paint.Style.STROKE -> g.draw(s)
            Paint.Style.FILL_AND_STROKE -> { g.fill(s); g.draw(s) }
        }
    }
    private fun applyShadowStroke(p: Paint) { g.stroke = BasicStroke(p.strokeWidth.coerceAtLeast(0.01f)) }

    fun drawRect(l: Float, t: Float, r: Float, b: Float, p: Paint) = paintShape(Rectangle2D.Float(l, t, r - l, b - t), p)
    fun drawRect(r: RectF, p: Paint) = drawRect(r.left, r.top, r.right, r.bottom, p)
    fun drawRoundRect(r: RectF, rx: Float, ry: Float, p: Paint) = paintShape(RoundRectangle2D.Float(r.left, r.top, r.width(), r.height(), rx * 2, ry * 2), p)
    fun drawCircle(x: Float, y: Float, r: Float, p: Paint) = paintShape(Ellipse2D.Float(x - r, y - r, 2 * r, 2 * r), p)
    fun drawOval(r: RectF, p: Paint) = paintShape(Ellipse2D.Float(r.left, r.top, r.width(), r.height()), p)
    fun drawLine(x0: Float, y0: Float, x1: Float, y1: Float, p: Paint) {
        applyPaint(p); g.stroke = g.stroke.let { s -> val d = p.pathEffect
            val cap = when (p.strokeCap) { Paint.Cap.ROUND -> BasicStroke.CAP_ROUND; Paint.Cap.SQUARE -> BasicStroke.CAP_SQUARE; else -> BasicStroke.CAP_BUTT }
            if (d != null) BasicStroke(p.strokeWidth.coerceAtLeast(0.01f), cap, BasicStroke.JOIN_MITER, 10f, d.intervals, d.phase) else BasicStroke(p.strokeWidth.coerceAtLeast(0.01f), cap, BasicStroke.JOIN_MITER, 10f) }
        g.draw(Line2D.Float(x0, y0, x1, y1))
    }
    fun drawPath(path: Path, p: Paint) = paintShape(path.p, p)
    fun drawArc(r: RectF, start: Float, sweep: Float, useCenter: Boolean, p: Paint) {
        // Android: sudut searah jarum jam dari jam 3; Java2D: berlawanan arah jarum jam
        paintShape(Arc2D.Float(r.left, r.top, r.width(), r.height(), -start, -sweep, if (useCenter) Arc2D.PIE else Arc2D.OPEN), p)
    }
    fun drawBitmap(b: Bitmap, m: Matrix, p: Paint?) { g.drawImage(b.img, m.at, null) }
    fun drawBitmap(b: Bitmap, src: Rect?, dst: RectF, p: Paint?) {
        val s = src ?: Rect(0, 0, b.width, b.height)
        g.drawImage(b.img, dst.left.toInt(), dst.top.toInt(), dst.right.toInt(), dst.bottom.toInt(), s.left, s.top, s.right, s.bottom, null)
    }

    fun drawText(text: String, x: Float, y: Float, p: Paint) {
        val font = p.font()
        g.font = font
        val fm = g.getFontMetrics(font)
        val sp = p.letterSpacing * p.textSize
        val total = if (sp == 0f) fm.stringWidth(text).toFloat() else fm.stringWidth(text) + sp * text.length
        var cx = when (p.textAlign) { Paint.Align.LEFT -> x; Paint.Align.CENTER -> x - total / 2f; Paint.Align.RIGHT -> x - total }
        fun paintStr(dx: Float, dy: Float, col: java.awt.Paint) {
            g.paint = col
            if (sp == 0f) g.drawString(text, cx + dx, y + dy)
            else { var px = cx; for (ch in text) { g.drawString(ch.toString(), px + dx, y + dy); px += fm.charWidth(ch) + sp } }
        }
        if (p.shadowR > 0f) paintStr(p.shadowDx, p.shadowDy, awtColor(p.shadowColor))
        val sh = p.shader
        paintStr(0f, 0f, if (sh != null) sh.toAwt(255) else awtColor(p.color))
    }
}
