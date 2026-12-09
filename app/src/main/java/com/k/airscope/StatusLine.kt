package com.k.airscope

/**
 * The one sentence at the top of the screen: what the radar thinks right now, in plain words.
 * "Indoors, quiet: 4 devices, nothing following you so far." / "On the road, busy: 23 devices, 2 cameras within 500 m."
 * Honest by construction: it only repeats what the engine already scored (following, attack tools, evil twins,
 * trackers riding along, hotspots moving with you, mapped cameras), says "so far" while a judgement is still young,
 * and says when there is no GPS to judge following by. Pure Kotlin.
 */
object StatusLine {
    /** How the line is coloured: calm (dim cyan), watch (amber: a camera or something riding along), alert (red). */
    enum class Tone { CALM, WATCH, ALERT }

    class Line(val text: String, val tone: Tone)

    /** The bits of a [DeviceView] the sentence looks at (so tests build these, not whole views). */
    class Item(
        val kind: Kind, val category: Category, val level: Level,
        val secTags: List<String> = emptyList(),
        /** Metres it has stayed with you while you moved. */
        val followM: Double = 0.0,
        /** Estimated or mapped distance (m). */
        val dist: Double = 0.0,
        /** Marked as yours, or ignored: never an alert. */
        val yours: Boolean = false,
        val inRadius: Boolean = true,
        /** The engine's "Hotspot moving with you" flag on a Wi-Fi network. */
        val hotspotMoving: Boolean = false,
    )

    class Facts(
        val scanning: Boolean,
        val items: List<Item>,
        val env: Env,
        val hasFix: Boolean,
        /** Marked place you are at right now (within its radius), else null. */
        val place: String? = null,
        /** Metres you have covered this session by GPS (null = no fix yet); "following" needs some. */
        val movedM: Double? = null,
    )

    const val CAMERA_RANGE_M = 500.0
    /** Below this much ground covered, "nothing following you" is still a young judgement. */
    const val SETTLED_M = 500.0

    fun idle(): Line = Line("Not listening. START and the radar says what it hears.", Tone.CALM)

    fun build(f: Facts): Line {
        if (!f.scanning) return idle()
        val real = f.items.filter { it.kind != Kind.MAP && it.inRadius }
        val n = real.size
        val setting = f.place?.let { "At $it" } ?: when (f.env) {
            Env.CAR -> "On the road"
            Env.OPEN -> "Outside"
            Env.INDOOR, Env.DENSE -> "Indoors"
        }
        if (n == 0) return Line("$setting: listening, nothing heard yet.", Tone.CALM)
        val crowd = when {
            n < 8 -> "quiet"
            n < 40 -> "busy"
            else -> "crowded"
        }
        val alerts = ArrayList<String>()
        var tone = Tone.CALM
        val strangers = real.filter { !it.yours }
        val following = strangers.count { "following" in it.secTags }
        if (following > 0) { alerts += if (following == 1) "one device is following you" else "$following devices are following you"; tone = Tone.ALERT }
        val tools = strangers.count { "attack-tool" in it.secTags }
        if (tools > 0) { alerts += if (tools == 1) "an attack tool is in range" else "$tools attack tools in range"; tone = Tone.ALERT }
        val twins = strangers.count { "evil-twin" in it.secTags }
        if (twins > 0) { alerts += if (twins == 1) "a possible evil twin of a network you know" else "$twins possible evil twins of networks you know"; tone = Tone.ALERT }
        val riders = strangers.filter { it.category == Category.TRACKER && it.followM > 400 && "following" !in it.secTags }
        if (riders.isNotEmpty()) {
            alerts += if (riders.size == 1) "a tracker has ridden along for ${fmtDistUnit(riders[0].followM)}" else "${riders.size} trackers riding along"
            if (tone == Tone.CALM) tone = Tone.WATCH
        }
        val hotspots = strangers.count { it.kind == Kind.WIFI && it.hotspotMoving && "following" !in it.secTags }
        if (hotspots > 0) { alerts += if (hotspots == 1) "a hotspot is moving with you" else "$hotspots hotspots moving with you"; if (tone == Tone.CALM) tone = Tone.WATCH }
        val cams = f.items.count { it.kind == Kind.MAP && it.category == Category.POLICE && it.dist <= CAMERA_RANGE_M }
        val parts = ArrayList<String>()
        parts += "$n device" + (if (n == 1) "" else "s")
        parts += alerts.take(2)
        if (cams > 0) { parts += if (cams == 1) "a camera within 500 m" else "$cams cameras within 500 m"; if (tone == Tone.CALM) tone = Tone.WATCH }
        if (alerts.isEmpty()) {
            parts += when {
                !f.hasFix -> "no GPS, so following can't be judged"
                (f.movedM ?: 0.0) < SETTLED_M -> "nothing following you so far"
                else -> "nothing following you"
            }
        }
        return Line("$setting, $crowd: " + parts.joinToString(", ") + ".", tone)
    }
}
