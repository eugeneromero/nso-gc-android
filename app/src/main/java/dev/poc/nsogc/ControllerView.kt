package dev.poc.nsogc

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/**
 * The controller artwork (res/drawable-nodpi/controller.webp, 2000 x 1500) mirroring the real controller:
 * pressed buttons glow and lighten, the sticks move, and L/R turn from gray to the C-stick yellow
 * with the trigger value games receive.
 * Grayed out while disconnected. Each button's exact shape is found in the artwork by flood fill from a
 * point inside it, so the coordinates below are artwork pixels.
 */
class ControllerView(context: Context) : View(context) {
    var connected = false
        set(v) { field = v; if (!v) { pressed = emptySet(); axes = FloatArray(6) }; invalidate() }
    private var pressed: Set<String> = emptySet()
    private var axes = FloatArray(6) // LX LY RX RY in -1..1 (Y down), L R triggers in 0..1

    fun show(buttons: List<String>, values: FloatArray) { pressed = buttons.toSet(); axes = values; invalidate() }

    private val shared = Art.get(context)
    private val art = shared.bitmap
    private val w = art.width
    private val h = art.height
    private val overlays = shared.overlays
    private val dpad = shared.dpad

    private val artPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { shader = BitmapShader(art, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
    // The shoulders recolored to the C-stick yellow, keeping their shading (and the L/R letters) by scaling
    // yellow with each pixel's brightness relative to the shoulder gray (about 0.85)
    private val yellowPaint = Paint(artPaint).apply {
        val y = floatArrayOf(0xFC / 255f, 0xC6 / 255f, 0x2D / 255f)
        colorFilter = ColorMatrixColorFilter(ColorMatrix(FloatArray(20).also { m ->
            for (ch in 0..2) { m[ch * 5] = y[ch] * 0.299f / 0.85f; m[ch * 5 + 1] = y[ch] * 0.587f / 0.85f; m[ch * 5 + 2] = y[ch] * 0.114f / 0.85f }
            m[18] = 1f
        }))
    }
    private val stickPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { shader = BitmapShader(art, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
    private val stickMatrix = Matrix()
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val glowPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply { color = Color.WHITE }
    private val outlinePaint = Paint(Paint.FILTER_BITMAP_FLAG).apply { color = Color.WHITE }
    private val fillPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply { color = 0x5AFFFFFF }
    private val coverPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val grayed = Paint().apply { colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) }); alpha = 110 }

    override fun onDraw(c: Canvas) {
        val s = min(width / w.toFloat(), height / h.toFloat())
        c.save()
        c.translate((width - w * s) / 2, (height - h * s) / 2)
        c.scale(s, s)
        if (!connected) c.saveLayer(0f, 0f, w.toFloat(), h.toFloat(), grayed)
        c.drawBitmap(art, 0f, 0f, bitmapPaint)

        // L/R fade to yellow as the trigger is pulled and light up at the end click; Z/ZL are redrawn over the glow
        trigger(c, "L", axes[4]); trigger(c, "R", axes[5])
        for (n in listOf("Z", "ZL")) overlays[n]?.let { c.drawBitmap(it.mask, it.left, it.top, artPaint) }

        stick(c, 444f, 588f, 112f, 0xFFB5B7C4.toInt(), 24f, axes[0], axes[1])
        stick(c, 1300f, 997f, 84f, 0xFFFCC62D.toInt(), 34f, axes[2], axes[3])

        for ((name, o) in overlays) if (name != "L" && name != "R" && name in pressed) highlight(c, o, 1f, true)
        // D-pad: one shape, each arm lit on its own by clipping to that side of the center square
        val l = dpad.left; val t = dpad.top; val r = l + dpad.mask.width; val b = t + dpad.mask.height
        val cx = (l + r) / 2; val cy = (t + b) / 2; val half = (r - l) / 6; val g = GLOW * 2
        for ((name, clip) in listOf(
            "Up" to RectF(l - g, t - g, r + g, cy - half), "Down" to RectF(l - g, cy + half, r + g, b + g),
            "Left" to RectF(l - g, t - g, cx - half, b + g), "Right" to RectF(cx + half, t - g, r + g, b + g),
        )) if (name in pressed) { c.save(); c.clipRect(clip); highlight(c, dpad, 1f, true); c.restore() }

        if (!connected) c.restore()
        c.restore()
    }

    private fun trigger(c: Canvas, name: String, value: Float) {
        val o = overlays[name] ?: return
        if (name in pressed) { yellowPaint.alpha = 255; highlight(c, o, 1f, true, yellowPaint) }
        else if (value > 0.02f) { yellowPaint.alpha = (255 * value).toInt(); c.drawBitmap(o.mask, o.left, o.top, yellowPaint) }
    }

    /** Glow around the button; when pressed also a white outline (the shape stamped around itself), the
     *  button redrawn over both, then lightened. */
    private fun highlight(c: Canvas, o: Overlay, glow: Float, pressed: Boolean, button: Paint = artPaint) {
        glowPaint.alpha = (255 * glow).toInt()
        c.drawBitmap(o.glow, o.glowLeft, o.glowTop, glowPaint)
        if (pressed) for (k in 0 until 12) {
            val a = k * Math.PI / 6
            c.drawBitmap(o.mask, o.left + OUTLINE * cos(a).toFloat(), o.top + OUTLINE * sin(a).toFloat(), outlinePaint)
        }
        c.drawBitmap(o.mask, o.left, o.top, button)
        if (pressed) c.drawBitmap(o.mask, o.left, o.top, fillPaint)
    }

    // The stick top is cut out (covered with its surround's color) and drawn again where the stick points.
    private fun stick(c: Canvas, cx: Float, cy: Float, r: Float, cover: Int, travel: Float, x: Float, y: Float) {
        val len = hypot(x, y).coerceAtLeast(1f) // diagonals stay inside the gate
        val dx = x / len * travel; val dy = y / len * travel
        if (abs(dx) < 0.5f && abs(dy) < 0.5f) return
        coverPaint.color = cover
        c.drawCircle(cx, cy, r + 1, coverPaint)
        stickMatrix.setTranslate(dx, dy)
        stickPaint.shader.setLocalMatrix(stickMatrix)
        c.drawCircle(cx + dx, cy + dy, r, stickPaint)
    }

    companion object { private const val OUTLINE = 6f }
}

private const val GLOW = 16f

private class Overlay(val left: Float, val top: Float, val mask: Bitmap, val glow: Bitmap, val glowLeft: Float, val glowTop: Float)

/** The artwork with ZL and Capture/Home/Chat added and every button's shape found: built once, shared by all views. */
private class Art private constructor(context: Context) {
    val bitmap: Bitmap = BitmapFactory.decodeResource(context.resources, R.drawable.controller,
        BitmapFactory.Options().apply { inScaled = false; inMutable = true })
    val overlays = HashMap<String, Overlay>()
    val dpad: Overlay

    init {
        val w = bitmap.width; val h = bitmap.height
        val art = bitmap
        val px = IntArray(w * h)
        art.getPixels(px, 0, w, 0, 0, w, h)
        // The artwork shows Z only; the NSO controller has ZL in the same place on the left, so mirror Z there
        val z = Masks.flood(px, w, h, 1700, 290, 20)
        val zPixels = IntArray(z.width * z.height) { if (z.inside[it]) px[(z.top + it / z.width) * w + z.left + it % z.width] else 0 }
        Canvas(art).apply {
            save(); scale(-1f, 1f, w / 2f, 0f)
            drawBitmap(Bitmap.createBitmap(zPixels, z.width, z.height, Bitmap.Config.ARGB_8888), z.left.toFloat(), z.top.toFloat(), null)
            restore()
            // Capture, Home and Chat in the empty space above Start, styled like Start
            val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFD5D5E0.toInt() }
            val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF3E3B86.toInt(); style = Paint.Style.STROKE; strokeWidth = 8f }
            for (p in listOf(fill, ring)) {
                drawRoundRect(RectF(838f, 378f, 902f, 442f), 8f, 8f, p)
                drawCircle(1000f, 410f, 35f, p)
                drawCircle(1130f, 410f, 33f, p)
            }
            val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF8C8C9A.toInt(); textSize = 40f; isFakeBoldText = true; textAlign = Paint.Align.CENTER }
            drawText("C", 1130f, 410f - (text.ascent() + text.descent()) / 2, text)
        }
        art.getPixels(px, 0, w, 0, 0, w, h)
        // name, a point inside the button, and how far (per RGB channel) its colors stray from that point's
        for ((name, x, y, tol) in listOf(
            Seed("A", 1500, 560, 70), Seed("B", 1310, 660, 60), Seed("X", 1785, 600, 50), Seed("Y", 1440, 420, 50),
            Seed("Start", 1000, 593, 40), Seed("L", 330, 200, 45), Seed("R", 1700, 240, 45),
            Seed("Z", 1700, 290, 20), Seed("ZL", 300, 290, 20), // Z sits on the body rim, whose colors are close
            Seed("Capture", 850, 395, 30), Seed("Home", 990, 400, 30), Seed("Chat", 1105, 410, 30), Seed("Dpad", 735, 950, 40),
        )) overlays[name] = overlay(Masks.flood(px, w, h, x, y, tol))
        dpad = overlays.remove("Dpad")!!
    }

    private data class Seed(val name: String, val x: Int, val y: Int, val tol: Int)

    private fun overlay(r: Masks.Region): Overlay {
        val shape = Bitmap.createBitmap(IntArray(r.width * r.height) { if (r.inside[it]) Color.WHITE else 0 }, r.width, r.height, Bitmap.Config.ARGB_8888)
        val offset = IntArray(2)
        val glow = shape.extractAlpha(Paint().apply { maskFilter = BlurMaskFilter(GLOW, BlurMaskFilter.Blur.NORMAL) }, offset)
        return Overlay(r.left.toFloat(), r.top.toFloat(), shape.extractAlpha(), glow, (r.left + offset[0]).toFloat(), (r.top + offset[1]).toFloat())
    }

    companion object {
        private var shared: Art? = null
        fun get(context: Context) = shared ?: Art(context.applicationContext).also { shared = it }
    }
}

/** Finds a button's shape in the artwork. Pure Kotlin on ARGB pixels, so it is unit-tested on the JVM. */
object Masks {
    class Region(val left: Int, val top: Int, val width: Int, val height: Int, val inside: BooleanArray)

    /**
     * Opaque pixels 4-connected to (sx, sy) whose R, G and B each differ from the seed's by at most tol,
     * with holes (letters, arrows) filled in. inside is row-major over the bounding box.
     */
    fun flood(px: IntArray, w: Int, h: Int, sx: Int, sy: Int, tol: Int): Region {
        val seed = px[sy * w + sx]
        fun near(p: Int) = (p ushr 24) >= 200 &&
            abs((p shr 16 and 255) - (seed shr 16 and 255)) <= tol &&
            abs((p shr 8 and 255) - (seed shr 8 and 255)) <= tol &&
            abs((p and 255) - (seed and 255)) <= tol
        val hit = BooleanArray(w * h)
        val queue = ArrayDeque<Int>()
        hit[sy * w + sx] = true; queue.add(sy * w + sx)
        var l = sx; var t = sy; var r = sx; var b = sy
        while (queue.isNotEmpty()) {
            val i = queue.removeFirst(); val x = i % w; val y = i / w
            l = min(l, x); r = maxOf(r, x); t = min(t, y); b = maxOf(b, y)
            for ((nx, ny) in arrayOf(x + 1 to y, x - 1 to y, x to y + 1, x to y - 1)) {
                if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue
                val j = ny * w + nx
                if (!hit[j] && near(px[j])) { hit[j] = true; queue.add(j) }
            }
        }
        // Holes: anything in the box not reachable from its border without crossing the shape
        val bw = r - l + 1; val bh = b - t + 1; val pw = bw + 2; val ph = bh + 2
        fun shape(x: Int, y: Int) = x in 1..bw && y in 1..bh && hit[(t + y - 1) * w + l + x - 1]
        val outside = BooleanArray(pw * ph)
        outside[0] = true; queue.add(0)
        while (queue.isNotEmpty()) {
            val i = queue.removeFirst(); val x = i % pw; val y = i / pw
            for ((nx, ny) in arrayOf(x + 1 to y, x - 1 to y, x to y + 1, x to y - 1)) {
                if (nx < 0 || ny < 0 || nx >= pw || ny >= ph) continue
                val j = ny * pw + nx
                if (!outside[j] && !shape(nx, ny)) { outside[j] = true; queue.add(j) }
            }
        }
        return Region(l, t, bw, bh, BooleanArray(bw * bh) { !outside[(it / bw + 1) * pw + it % bw + 1] })
    }
}
