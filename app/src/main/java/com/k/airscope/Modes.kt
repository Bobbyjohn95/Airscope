package com.k.airscope

/**
 * v3.3 modes: Walk, Drive or Home, picked from what the app already knows (no new sensors, no new permission):
 * the distance model says "inside a car" -> Drive; you are at one of your marked places -> Home; otherwise Walk.
 * Each mode keeps its own scan radius and alert level, so a radius or alert choice made in the car is not what you
 * get back at home. The pick can be pinned by hand; it is shown in the stats line, logged once per switch and never
 * raises a notification by itself. Pure Kotlin so the choice and its wording are unit-tested.
 */
enum class ScanMode(val label: String) { WALK("Walk"), DRIVE("Drive"), HOME("Home") }

/** What one mode wants: scan radius in m (0 = everything in range) and alert level (0 critical only, 1 normal, 2 everything). */
data class ModeSettings(val radiusM: Int, val alertLevel: Int) {
    fun normalized() = ModeSettings(radiusM.coerceIn(0, 5000), alertLevel.coerceIn(0, 2))
}

object Modes {
    /** Out of the box every mode behaves as the app always did; the point is that each one remembers its own choice. */
    val DEFAULT = ModeSettings(0, 1)
    val ALERT_WORDS = arrayOf("critical only", "normal", "everything")

    /** Engine thread: which mode fits right now. Driving wins (a marked place next to the road is still a drive). */
    fun pick(env: Env, atPlace: Boolean): ScanMode = when {
        env == Env.CAR -> ScanMode.DRIVE
        atPlace -> ScanMode.HOME
        else -> ScanMode.WALK
    }

    fun radiusWords(radiusM: Int): String = if (radiusM <= 0) "everything in range" else "within " + fmtDistUnit(radiusM.toDouble())

    /** "Drive mode: everything in range, alerts normal" */
    fun describe(mode: ScanMode, s: ModeSettings): String = "${mode.label} mode: ${radiusWords(s.radiusM)}, alerts ${ALERT_WORDS[s.alertLevel.coerceIn(0, 2)]}"

    /** The MORE menu line: the mode, whether it was picked for you, and what it does. */
    fun menuLine(mode: ScanMode, auto: Boolean, s: ModeSettings): String =
        "Mode: ${mode.label}" + (if (auto) " (auto)" else " (pinned)") + ": ${radiusWords(s.radiusM)}, alerts ${ALERT_WORDS[s.alertLevel.coerceIn(0, 2)]} (tap to change)"

    /** Tap cycle for the menu line: auto -> Walk -> Drive -> Home -> auto. Returns (auto, mode). */
    fun next(auto: Boolean, mode: ScanMode): Pair<Boolean, ScanMode> = when {
        auto -> false to ScanMode.WALK
        mode == ScanMode.HOME -> true to mode
        else -> false to ScanMode.values()[mode.ordinal + 1]
    }

    /**
     * Settings loaded from the phone. Before v3.3 there was one radius and one alert level; the first start after the
     * update gives every mode those values, so the update changes nothing until you tune a mode. [stored] holds the
     * per-mode values that exist (missing = not stored yet), [legacy] the old pair (null when there never was one).
     */
    fun migrate(stored: Map<ScanMode, ModeSettings>, legacy: ModeSettings?): Map<ScanMode, ModeSettings> {
        val seed = (legacy ?: DEFAULT).normalized()
        return ScanMode.values().associateWith { (stored[it] ?: seed).normalized() }
    }
}
