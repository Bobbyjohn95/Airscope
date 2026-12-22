package com.k.airscope

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View

/**
 * The loading screen shown on every open (K, 2026-12-22): poster art, the name, a loading bar and one tip, in the
 * style of a game's loading screen. It is an overlay on top of the normal screen, which keeps working underneath;
 * nothing waits for it. A tap ends it at once; it ends by itself after [DURATION_MS]. No animation but the bar.
 */
class IntroView(ctx: Context, private val onDone: () -> Unit) : View(ctx) {
    companion object {
        const val DURATION_MS = 2200L
        /** Plain-words tips, one per open, in order (the index is kept in prefs so each open shows the next). */
        val TIPS = listOf(
            "AirScope only listens. It never connects to, probes or transmits to anything.",
            "Tap a device to track it; long-press a row for everything the app knows about it.",
            "The sentence at the top is the radar's honest summary: cyan calm, amber watch, red alert.",
            "\"Following you\" needs the same device heard 3 times across 1.5 km of your way. Under 2 km it says \"so far\".",
            "Walk, Drive and Home modes pick themselves; MORE → Mode pins one with its own radius and alerts.",
            "Four buzz patterns: 3 long = following, fast 4 = attack tool, 1 firm = camera, 2 short = tracker.",
            "A rough position (network or last known) centres the map; only a real GPS fix places devices.",
            "STOP writes a trip report: distance, devices, who followed, cameras passed. MORE keeps the last one.",
            "Mark a place (MORE → Places) and the app learns what belongs there, then flags what is new.",
            "The map tiles are OpenStreetMap via OpenFreeMap; camera positions come from OpenStreetMap too.",
            "Updates install by themselves from GitHub Releases, signed with your key; the app asks you to restart.",
            "Grades A–F on Wi-Fi networks: A is WPA3, F is open. Don't send anything private over an F.",
        )
    }

    private val t0 = SystemClock.elapsedRealtime()
    private val tip: String = run {
        val i = Prefs.getLong(ctx, "intro_tip").toInt()
        Prefs.putLong(ctx, "intro_tip", (i + 1).toLong())
        TIPS[((i % TIPS.size) + TIPS.size) % TIPS.size]
    }
    private val art = try { resources.getDrawable(R.drawable.intro_figure, ctx.theme) } catch (_: Exception) { null }
    private var done = false
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mono = Typeface.MONOSPACE
    private val bold = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)

    init { isClickable = true; setBackgroundColor(Ui.BG); contentDescription = "AirScope loading screen. Tap to skip." }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_DOWN) finish()
        return true
    }

    private fun finish() {
        if (done) return
        done = true
        onDone()
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val dp = resources.displayMetrics.density
        val elapsed = SystemClock.elapsedRealtime() - t0
        val frac = (elapsed.toFloat() / DURATION_MS).coerceIn(0f, 1f)

        // Poster: the figure fills the height, right of centre; the title sits over its left edge.
        art?.let {
            // Ends above the tip plate (the figure's phone must not sit behind the text). Drawn at most 1600 px tall
            // (the vector caches a bitmap of its bounds) and scaled to the screen.
            val target = h - 130 * dp
            val ah = minOf(target, 1600f); val aw = ah * 600f / 800f; val sc = target / ah
            val left = (w / sc - aw) * 0.72f
            it.setBounds(left.toInt(), 0, (left + aw).toInt(), ah.toInt())
            c.save(); c.scale(sc, sc); it.draw(c); c.restore()
        }
        // Scanlines: cheap, drawn once per frame as thin lines
        p.style = Paint.Style.FILL; p.color = Color.BLACK; p.alpha = 46
        var y = 0f
        while (y < h) { c.drawRect(0f, y, w, y + 1.5f * dp, p); y += 4 * dp }
        p.alpha = 255

        // Title
        p.typeface = bold; p.textSize = 44 * dp; p.color = Ui.CYAN
        p.setShadowLayer(14 * dp, 0f, 0f, Ui.CYAN)
        c.drawText("AIRSCOPE", 20 * dp, h * 0.16f, p)
        p.clearShadowLayer()
        p.typeface = mono; p.textSize = 13 * dp; p.color = Color.parseColor("#FF2BD6")
        c.drawText("// PASSIVE RF HUD", 22 * dp, h * 0.16f + 22 * dp, p)

        // Tip (wrapped), bottom-left, over a dark plate
        p.textSize = 13 * dp; p.color = Color.LTGRAY
        val maxW = w - 40 * dp
        val lines = wrap(tip, maxW)
        val lineH = 18 * dp
        val baseY = h - 96 * dp - lineH * (lines.size - 1)
        p.color = Ui.BG; p.alpha = 190
        c.drawRect(12 * dp, baseY - 22 * dp, w - 12 * dp, h - 84 * dp, p)
        p.alpha = 255
        p.color = Ui.AMBER; c.drawText("TIP", 20 * dp, baseY - 6 * dp, p)
        p.color = Color.LTGRAY
        for ((i, l) in lines.withIndex()) c.drawText(l, 20 * dp, baseY + 14 * dp + i * lineH, p)

        // Loading bar
        val bx = 20 * dp; val bw = w - 40 * dp; val by = h - 56 * dp
        p.color = Ui.GRID; c.drawRect(bx, by, bx + bw, by + 6 * dp, p)
        p.color = Ui.CYAN; c.drawRect(bx, by, bx + bw * frac, by + 6 * dp, p)
        p.color = Ui.DIM; p.textSize = 11 * dp
        c.drawText("LOADING", bx, by + 24 * dp, p)
        val skip = "TAP TO SKIP"
        c.drawText(skip, bx + bw - p.measureText(skip), by + 24 * dp, p)

        if (elapsed >= DURATION_MS) finish() else postInvalidateOnAnimation()
    }

    private fun wrap(text: String, maxW: Float): List<String> {
        val out = ArrayList<String>()
        var line = StringBuilder()
        for (word in text.split(' ')) {
            val trial = if (line.isEmpty()) word else "$line $word"
            if (p.measureText(trial) > maxW && line.isNotEmpty()) { out += line.toString(); line = StringBuilder(word) }
            else { line = StringBuilder(trial) }
        }
        if (line.isNotEmpty()) out += line.toString()
        return out
    }
}
