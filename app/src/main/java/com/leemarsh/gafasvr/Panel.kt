package com.leemarsh.gafasvr

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.RectF
import android.graphics.Typeface
import android.opengl.Matrix
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class Kind { BITMAP, VIDEO, WEB }

class Button(
    var label: String,
    val rect: RectF,
    var image: Bitmap? = null,
    val left: Boolean = false,
    val action: () -> Unit
)

/**
 * Un panel flotando en la sala. Se dibuja con Canvas de Android en un Bitmap
 * y luego se sube como textura. yaw/pitch en grados, distancia y ancho en metros.
 */
class Panel(
    val kind: Kind,
    val pxW: Int,
    val pxH: Int,
    val widthM: Float,
    val yaw: Float,
    pitch: Float,
    val dist: Float,
    provided: Bitmap? = null
) {
    /** Se pueden cambiar con place(): inclinación (grados) y tamaño (1 = normal). */
    var pitch = pitch
        private set
    var zoom = 1f
        private set
    /** Mitad del alto del panel, en grados vista desde el centro. */
    fun halfAngle() = Math.toDegrees(kotlin.math.atan((heightM * zoom / 2f / dist).toDouble())).toFloat()
    val heightM = widthM * pxH / pxW
    private val ownsBitmap = provided == null
    val bitmap: Bitmap? = provided
        ?: if (kind == Kind.BITMAP) Bitmap.createBitmap(pxW, pxH, Bitmap.Config.ARGB_8888) else null
    var tex = 0
    @Volatile var dirty = true
    val buttons = ArrayList<Button>()
    var hovered: Button? = null
    var painter: (Canvas) -> Unit = {}
    var onFreeClick: ((Float, Float) -> Unit)? = null
    val model = FloatArray(16)
    private val inv = FloatArray(16)

    init { place(pitch, 1f) }

    fun place(newPitch: Float, newZoom: Float) {
        pitch = newPitch
        zoom = newZoom
        Matrix.setIdentityM(model, 0)
        Matrix.rotateM(model, 0, yaw, 0f, 1f, 0f)
        Matrix.rotateM(model, 0, pitch, 1f, 0f, 0f)
        Matrix.translateM(model, 0, 0f, 0f, -dist)
        Matrix.scaleM(model, 0, widthM * zoom, heightM * zoom, 1f)
        Matrix.invertM(inv, 0, model, 0)
    }

    fun btn(label: String, l: Float, t: Float, r: Float, b: Float, image: Bitmap? = null,
            left: Boolean = false, action: () -> Unit): Button {
        val x = Button(label, RectF(l, t, r, b), image, left, action)
        buttons.add(x)
        return x
    }

    fun interactive() = buttons.isNotEmpty() || onFreeClick != null

    fun render() {
        val b = bitmap ?: return
        if (!ownsBitmap || b.isRecycled) return
        val c = Canvas(b)
        painter(c)
        for (x in buttons) Ui.button(c, x, x === hovered)
    }

    /** Devuelve (distancia, x en píxeles, y en píxeles) si la mirada toca el panel. */
    fun hit(d: FloatArray): FloatArray? {
        val c = FloatArray(4)
        Matrix.multiplyMV(c, 0, model, 0, floatArrayOf(0f, 0f, 0f, 1f), 0)
        val n = FloatArray(4)
        Matrix.multiplyMV(n, 0, model, 0, floatArrayOf(0f, 0f, 1f, 0f), 0)
        val dn = d[0] * n[0] + d[1] * n[1] + d[2] * n[2]
        if (dn > -1e-4f) return null
        val t = (c[0] * n[0] + c[1] * n[1] + c[2] * n[2]) / dn
        if (t <= 0f) return null
        val p = floatArrayOf(d[0] * t, d[1] * t, d[2] * t, 1f)
        val l = FloatArray(4)
        Matrix.multiplyMV(l, 0, inv, 0, p, 0)
        if (abs(l[0]) > 0.5f || abs(l[1]) > 0.5f) return null
        return floatArrayOf(t, (l[0] + 0.5f) * pxW, (0.5f - l[1]) * pxH)
    }

    fun release() {
        Gl.deleteTex(tex)
        tex = 0
        if (kind == Kind.BITMAP) bitmap?.recycle()
    }
}

/** Estilo de los paneles: sala de cine oscura con rojo de butaca. */
object Ui {
    const val WHITE = 0xFFFFFFFF.toInt()
    const val MUTE = 0xFFA6A6B4.toInt()
    const val RED = 0xFFE0303F.toInt()
    private const val BTN = 0xFF2A2A35.toInt()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 12f; color = RED }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) }

    fun background(c: Canvas, w: Int, h: Int) {
        c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        fill.color = 0xF2141419.toInt()
        c.drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), 44f, 44f, fill)
    }

    fun field(c: Canvas, l: Float, t: Float, r: Float, b: Float) {
        fill.color = 0xFF07070A.toInt()
        c.drawRoundRect(RectF(l, t, r, b), 18f, 18f, fill)
    }

    fun text(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int,
             maxW: Float = 10000f, align: Paint.Align = Paint.Align.LEFT) {
        txt.textSize = size
        txt.color = color
        txt.textAlign = align
        c.drawText(fit(s, maxW), x, y, txt)
    }

    private fun fit(s: String, maxW: Float): String {
        if (txt.measureText(s) <= maxW) return s
        var e = s.length
        while (e > 0 && txt.measureText(s.substring(0, e) + "…") > maxW) e--
        return s.substring(0, e) + "…"
    }

    fun button(c: Canvas, b: Button, hover: Boolean) {
        val r = b.rect
        val img = b.image
        if (img != null && !img.isRecycled) {
            fill.color = 0xFF000000.toInt()
            c.drawRoundRect(r, 24f, 24f, fill)
            c.save()
            c.clipPath(Path().apply { addRoundRect(r, 24f, 24f, Path.Direction.CW) })
            val s = max(r.width() / img.width, r.height() / img.height)
            val dw = img.width * s
            val dh = img.height * s
            c.drawBitmap(img, null, RectF(r.centerX() - dw / 2, r.centerY() - dh / 2, r.centerX() + dw / 2, r.centerY() + dh / 2), fill)
            c.restore()
            if (hover) c.drawRoundRect(r, 24f, 24f, stroke)
            return
        }
        fill.color = if (hover) RED else BTN
        c.drawRoundRect(r, 24f, 24f, fill)
        val size = min(r.height() * 0.36f, 54f)
        txt.textSize = size
        txt.color = WHITE
        val y = r.centerY() + size * 0.35f
        if (b.left) {
            txt.textAlign = Paint.Align.LEFT
            c.drawText(fit(b.label, r.width() - 60f), r.left + 30f, y, txt)
        } else {
            txt.textAlign = Paint.Align.CENTER
            c.drawText(fit(b.label, r.width() - 30f), r.centerX(), y, txt)
        }
    }
}
