import android.graphics.*
fun main() {
    val b = Bitmap.createBitmap(600, 200, Bitmap.Config.ARGB_8888); val c = Canvas(b)
    val bg = Paint(); bg.color = Color.rgb(20, 20, 40); c.drawRect(0f, 0f, 600f, 200f, bg)
    val p = Paint(Paint.ANTI_ALIAS_FLAG); p.color = Color.WHITE; p.textSize = 60f; p.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD_ITALIC)
    c.drawText("MotoGP 123", 20f, 90f, p)
    val g = Paint(); g.shader = LinearGradient(0f, 120f, 600f, 120f, Color.RED, Color.BLUE, Shader.TileMode.CLAMP); c.drawRect(20f, 120f, 580f, 160f, g)
    javax.imageio.ImageIO.write(b.img, "png", java.io.File("/tmp/smoke.png")); println("ok")
}
