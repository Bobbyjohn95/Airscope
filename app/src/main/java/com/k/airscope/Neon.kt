package com.k.airscope

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.graphics.drawable.StateListDrawable
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.View
import android.widget.TextView

/**
 * The cyberpunk look (K, 2026-12-22): angular cut-corner panels, neon strokes, a glow under the title, scanlines
 * over the map. All drawn by hand (no library), cheap: the drawables are static, the scanlines a static pattern
 * drawn once, the glow one shadow layer on one TextView.
 */
object Neon {
    val MAGENTA = Color.parseColor("#FF2BD6")
    val ACID = Color.parseColor("#39FF14")

    /** An outline with two cut corners (top-left and bottom-right), optionally filled. */
    class CutCorner(private val stroke: Int, private val fill: Int, private val strokeW: Float, private val cut: Float) : Drawable() {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val path = Path()
        private var alpha = 255
        private fun scaled(color: Int): Int = (color and 0x00FFFFFF) or ((Color.alpha(color) * alpha / 255) shl 24)
        override fun draw(c: Canvas) {
            val b = bounds
            val l = b.left + strokeW / 2; val t = b.top + strokeW / 2; val r = b.right - strokeW / 2; val btm = b.bottom - strokeW / 2
            path.reset()
            path.moveTo(l + cut, t); path.lineTo(r, t); path.lineTo(r, btm - cut); path.lineTo(r - cut, btm); path.lineTo(l, btm); path.lineTo(l, t + cut); path.close()
            if (Color.alpha(fill) > 0) { p.style = Paint.Style.FILL; p.color = scaled(fill); c.drawPath(path, p) }
            p.style = Paint.Style.STROKE; p.strokeWidth = strokeW; p.color = scaled(stroke); c.drawPath(path, p)
        }
        override fun setAlpha(alpha: Int) { if (this.alpha != alpha) { this.alpha = alpha; invalidateSelf() } }
        override fun getAlpha(): Int = alpha
        override fun setColorFilter(cf: ColorFilter?) { p.colorFilter = cf; invalidateSelf() }
        @Deprecated("Deprecated in Java") override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    /** A button background: cut-corner outline, a faint fill when pressed. */
    fun button(ctx: Context, color: Int = Ui.CYAN, filled: Boolean = false): Drawable {
        val d = ctx.resources.displayMetrics.density
        val cut = 6 * d
        val normal = CutCorner(color, if (filled) color else Color.TRANSPARENT, 1 * d, cut)
        // Pressed: a faint fill on an outline button; a thicker white-ish stroke on a filled one, so both give feedback
        val pressed = if (filled) CutCorner(Color.WHITE, color, 2f * d, cut) else CutCorner(color, (color and 0x00FFFFFF) or (0x55 shl 24), 1.5f * d, cut)
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), pressed)
            addState(intArrayOf(), normal)
        }
    }

    /** A translucent panel behind map tools. */
    fun panel(ctx: Context, color: Int = Ui.CYAN): Drawable {
        val d = ctx.resources.displayMetrics.density
        return CutCorner(color, Color.argb(200, 5, 9, 12), 1 * d, 5 * d)
    }

    /** Neon glow under a text view (one shadow layer: cheap, drawn once per text change). */
    fun glow(tv: TextView, color: Int, radiusDp: Float = 10f) {
        val d = tv.resources.displayMetrics.density
        tv.setShadowLayer(radiusDp * d, 0f, 0f, color)
    }

    /** "AIRSCOPE" in cyan, " // PASSIVE RF HUD" in magenta, as one line. */
    fun title(): CharSequence {
        val s = SpannableString("AIRSCOPE // PASSIVE RF HUD")
        s.setSpan(ForegroundColorSpan(Ui.CYAN), 0, 8, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        s.setSpan(ForegroundColorSpan(MAGENTA), 8, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return s
    }

    /** Scanlines over the map: a static overlay (one thin dark line every 4 dp), never consumes touches. */
    class Scanlines(ctx: Context) : View(ctx) {
        private val p = Paint().apply { color = Color.BLACK; alpha = 40 }
        init { isClickable = false; isFocusable = false }
        override fun onDraw(c: Canvas) {
            val d = resources.displayMetrics.density
            val step = Math.round(4 * d).toFloat(); val th = maxOf(1f, Math.round(1.2f * d).toFloat()) // whole pixels: no shimmer
            var y = 0f
            while (y < height) { c.drawRect(0f, y, width.toFloat(), y + th, p); y += step }
        }
    }
}
