package com.musedeck.app

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import kotlin.math.cos
import kotlin.math.sin

/** Ikon outline satu gaya (stroke 1.8/24, ujung membulat),
 *  meniru gaya ikon screenshot MUSENATIX: orang, pulse, chip, gear.
 *  Digambar vektor, bukan glyph font/emoji yang bisa jadi tofu. */
enum class DeckIcon {
    ACCOUNT, MONITOR, SESSION, SETTINGS,
    PLAY, CHAT, SHIELD, CODE, REFRESH, REPORT,
    MOON, SUN, SWAP, TAG, PIN, PENCIL, TRASH, IMAGE, LOCK, BELL, HOME
}

class DeckIconDrawable(
    private val icon: DeckIcon,
    color: Int,
    private val sizePx: Int
) : Drawable() {
    var tintColor: Int = color
        set(value) { field = value; invalidateSelf() }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    override fun getIntrinsicWidth(): Int = sizePx
    override fun getIntrinsicHeight(): Int = sizePx
    override fun setAlpha(alpha: Int) { paint.alpha = alpha; fill.alpha = alpha }
    override fun setColorFilter(cf: ColorFilter?) {
        paint.colorFilter = cf; fill.colorFilter = cf
    }
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun draw(canvas: Canvas) {
        val b = bounds
        val s = minOf(b.width(), b.height()) / 24f
        canvas.save()
        canvas.translate(b.left.toFloat(), b.top.toFloat())
        canvas.scale(s, s)
        paint.color = tintColor
        fill.color = tintColor
        paint.strokeWidth = 1.8f
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) =
            canvas.drawLine(x1, y1, x2, y2, paint)
        fun circle(cx: Float, cy: Float, r: Float) =
            canvas.drawCircle(cx, cy, r, paint)
        fun rrect(l: Float, t: Float, r: Float, bt: Float, rad: Float) =
            canvas.drawRoundRect(RectF(l, t, r, bt), rad, rad, paint)
        fun path(block: Path.() -> Unit) {
            val p = Path(); p.block(); canvas.drawPath(p, paint)
        }
        when (icon) {
            DeckIcon.ACCOUNT -> {
                circle(12f, 8f, 3.6f)
                path {
                    moveTo(5f, 20f)
                    cubicTo(5.6f, 16.4f, 8.6f, 14.6f, 12f, 14.6f)
                    cubicTo(15.4f, 14.6f, 18.4f, 16.4f, 19f, 20f)
                }
            }
            DeckIcon.MONITOR -> path {
                moveTo(3f, 12f); lineTo(7f, 12f); lineTo(10f, 5.5f)
                lineTo(14f, 18.5f); lineTo(17f, 12f); lineTo(21f, 12f)
            }
            DeckIcon.SESSION -> {
                rrect(7f, 7f, 17f, 17f, 2f)
                rrect(10.2f, 10.2f, 13.8f, 13.8f, 1f)
                for (p in listOf(9.5f, 12f, 14.5f)) {
                    line(p, 4f, p, 7f); line(p, 17f, p, 20f)
                    line(4f, p, 7f, p); line(17f, p, 20f, p)
                }
            }
            DeckIcon.SETTINGS -> {
                circle(12f, 12f, 3.2f)
                for (i in 0 until 8) {
                    val a = Math.toRadians(i * 45.0)
                    val c = cos(a).toFloat(); val sn = sin(a).toFloat()
                    line(12f + 5.6f * c, 12f + 5.6f * sn,
                        12f + 8.4f * c, 12f + 8.4f * sn)
                }
                circle(12f, 12f, 5.6f)
            }
            DeckIcon.PLAY -> {
                val p = Path().apply {
                    moveTo(8f, 5.5f); lineTo(19f, 12f); lineTo(8f, 18.5f); close()
                }
                canvas.drawPath(p, fill)
            }
            DeckIcon.CHAT -> {
                rrect(4f, 5f, 20f, 16f, 3f)
                path { moveTo(8f, 16f); lineTo(8f, 20f); lineTo(13f, 16f) }
            }
            DeckIcon.LOCK -> {
                rrect(5.5f, 10.5f, 18.5f, 20f, 2.5f)
                path {
                    moveTo(8.5f, 10.5f); lineTo(8.5f, 8f)
                    cubicTo(8.5f, 5.8f, 10f, 4.5f, 12f, 4.5f)
                    cubicTo(14f, 4.5f, 15.5f, 5.8f, 15.5f, 8f)
                    lineTo(15.5f, 10.5f)
                }
                canvas.drawCircle(12f, 15.2f, 1.3f, fill)
            }
            DeckIcon.SHIELD -> path {
                moveTo(12f, 3.5f); lineTo(19f, 6f); lineTo(19f, 11.5f)
                cubicTo(19f, 16.5f, 16f, 19.4f, 12f, 20.8f)
                cubicTo(8f, 19.4f, 5f, 16.5f, 5f, 11.5f)
                lineTo(5f, 6f); close()
            }
            DeckIcon.CODE -> {
                path { moveTo(8.5f, 7f); lineTo(4f, 12f); lineTo(8.5f, 17f) }
                path { moveTo(15.5f, 7f); lineTo(20f, 12f); lineTo(15.5f, 17f) }
            }
            DeckIcon.REFRESH -> {
                path {
                    moveTo(20f, 12f)
                    arcTo(RectF(4.5f, 4.5f, 19.5f, 19.5f), 0f, 300f, false)
                }
                path { moveTo(20.2f, 5f); lineTo(20f, 9.4f); lineTo(15.8f, 8.6f) }
            }
            DeckIcon.REPORT -> {
                path {
                    moveTo(6f, 21f); lineTo(6f, 4f)
                    cubicTo(9.5f, 2.8f, 13f, 5.6f, 18f, 4.2f)
                    lineTo(18f, 12.5f)
                    cubicTo(13f, 13.9f, 9.5f, 11.1f, 6f, 12.3f)
                }
            }
            DeckIcon.MOON -> path {
                moveTo(20f, 14.5f)
                arcTo(RectF(4f, 4f, 20f, 20f), 55f, 250f, false)
                cubicTo(15f, 17f, 15f, 7f, 20f, 14.5f)
            }
            DeckIcon.SUN -> {
                circle(12f, 12f, 4f)
                for (i in 0 until 8) {
                    val a = Math.toRadians(i * 45.0)
                    val c = cos(a).toFloat(); val sn = sin(a).toFloat()
                    line(12f + 6.4f * c, 12f + 6.4f * sn,
                        12f + 8.8f * c, 12f + 8.8f * sn)
                }
            }
            DeckIcon.SWAP -> {
                path { moveTo(4f, 8f); lineTo(17f, 8f) }
                path { moveTo(14f, 4.8f); lineTo(17.4f, 8f); lineTo(14f, 11.2f) }
                path { moveTo(20f, 16f); lineTo(7f, 16f) }
                path { moveTo(10f, 12.8f); lineTo(6.6f, 16f); lineTo(10f, 19.2f) }
            }
            DeckIcon.TAG -> {
                path {
                    moveTo(4f, 4f); lineTo(11f, 4f); lineTo(20f, 13f)
                    lineTo(13f, 20f); lineTo(4f, 11f); close()
                }
                canvas.drawCircle(8f, 8f, 1.4f, fill)
            }
            DeckIcon.PIN -> {
                path {
                    moveTo(9f, 4f); lineTo(15f, 4f); lineTo(14f, 10f)
                    lineTo(18f, 14f); lineTo(6f, 14f); lineTo(10f, 10f); close()
                }
                line(12f, 14f, 12f, 20.5f)
            }
            DeckIcon.PENCIL -> path {
                moveTo(5f, 19f); lineTo(6.2f, 15.2f); lineTo(16.5f, 4.9f)
                lineTo(19.1f, 7.5f); lineTo(8.8f, 17.8f); close()
            }
            DeckIcon.TRASH -> {
                line(4.5f, 6.5f, 19.5f, 6.5f)
                path {
                    moveTo(6.5f, 6.5f); lineTo(7.4f, 20f); lineTo(16.6f, 20f)
                    lineTo(17.5f, 6.5f)
                }
                path { moveTo(9.5f, 6.5f); lineTo(10f, 4f); lineTo(14f, 4f); lineTo(14.5f, 6.5f) }
                line(10f, 10.5f, 10.4f, 16.5f); line(14f, 10.5f, 13.6f, 16.5f)
            }
            DeckIcon.IMAGE -> {
                rrect(4f, 5f, 20f, 19f, 2.5f)
                circle(9f, 10f, 1.6f)
                path {
                    moveTo(5f, 17.5f); lineTo(10f, 13f); lineTo(13.5f, 16f)
                    lineTo(16f, 14f); lineTo(19f, 17f)
                }
            }
            DeckIcon.HOME -> {
                path {
                    moveTo(4.5f, 11f); lineTo(12f, 4.5f); lineTo(19.5f, 11f)
                }
                path {
                    moveTo(6.5f, 9.5f); lineTo(6.5f, 19.5f)
                    lineTo(17.5f, 19.5f); lineTo(17.5f, 9.5f)
                }
                path {
                    moveTo(10f, 19.5f); lineTo(10f, 14.5f)
                    lineTo(14f, 14.5f); lineTo(14f, 19.5f)
                }
            }
            DeckIcon.BELL -> {
                path {
                    moveTo(6f, 17f); lineTo(18f, 17f)
                    cubicTo(16.8f, 15.6f, 16.5f, 14f, 16.5f, 11.5f)
                    cubicTo(16.5f, 8.2f, 14.6f, 5.8f, 12f, 5.8f)
                    cubicTo(9.4f, 5.8f, 7.5f, 8.2f, 7.5f, 11.5f)
                    cubicTo(7.5f, 14f, 7.2f, 15.6f, 6f, 17f)
                }
                path { moveTo(10f, 19.5f); cubicTo(10.8f, 20.6f, 13.2f, 20.6f, 14f, 19.5f) }
            }
        }
        canvas.restore()
    }
}

/** Cincin progres ringkasan akun gaya screenshot: trek abu gelap,
 *  busur putih membulat sesuai fraksi akun ON. */
class DeckRingDrawable(
    private val fraction: Float,
    private val arcColor: Int,
    private val trackColor: Int,
    private val strokePx: Float
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    override fun draw(canvas: Canvas) {
        val b = bounds
        val inset = strokePx / 2f + 2f
        val rect = RectF(
            b.left + inset, b.top + inset,
            b.right - inset, b.bottom - inset)
        paint.strokeWidth = strokePx
        paint.color = trackColor
        canvas.drawArc(rect, 0f, 360f, false, paint)
        if (fraction > 0f) {
            paint.color = arcColor
            canvas.drawArc(
                rect, -90f, 360f * fraction.coerceIn(0f, 1f), false, paint)
        }
    }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(cf: ColorFilter?) { paint.colorFilter = cf }
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
