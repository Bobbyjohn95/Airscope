package com.k.airscope

/**
 * What to do with a position Android hands us, and what to tell you while there is none. Pure Kotlin.
 *
 * Two kinds of position:
 * - PRECISE (±150 m or better, GPS or a fused fix that is as good as GPS): goes through the Kalman filter and
 *   places devices (that still needs ±20 m, see GeoTracker.positionAt).
 * - ROUGH (worse than ±150 m, up to ±[ROUGH_MAX_M]; network location, a coarse fused fix, or a last-known position
 *   up to [LAST_KNOWN_MAX_S] old): never placed devices, never counts distance, never learns a place; it only centres
 *   the map, loads the camera data for the area and tells you roughly where you are instead of "waiting for GPS".
 *   A rough position is used only while there has been no precise one for [PRECISE_HOLD_S].
 */
object FixPolicy {
    const val PRECISE_MAX_M = 150.0
    const val ROUGH_MAX_M = 5_000.0
    /** A last-known position this old still says where you roughly are (a phone rarely moves 5 km in half an hour unnoticed). */
    const val LAST_KNOWN_MAX_S = 30 * 60
    /** A rough fix is ignored while a precise one is this fresh. */
    const val PRECISE_HOLD_S = 30
    /** A fused fix at least this sharp is as good as GPS. */
    const val FUSED_PRECISE_M = 30.0

    enum class Use { PRECISE, ROUGH, DROP }

    /**
     * @param provider "gps", "network", "fused" (or anything else).
     * @param accM reported accuracy (m); null = none reported.
     * @param ageS how old the fix is (0 for a live update; a last-known position carries its age).
     * @param sinceGpsS seconds since the last GPS-class fix (GPS, or fused as sharp as GPS), or null if there was none.
     */
    fun use(provider: String?, accM: Double?, ageS: Long, sinceGpsS: Long?): Use {
        if (accM == null || accM.isNaN() || accM <= 0.0) return Use.DROP
        if (ageS > LAST_KNOWN_MAX_S) return Use.DROP
        val gpsClass = provider == "gps" || (provider == "fused" && accM <= FUSED_PRECISE_M)
        if (accM <= PRECISE_MAX_M && ageS <= 120) {
            // A live coarse fix (network) only fills in once GPS has been quiet for 10 s (indoors); see GeoTracker.
            return if (gpsClass || sinceGpsS == null || sinceGpsS >= 10) Use.PRECISE else Use.DROP
        }
        if (accM > ROUGH_MAX_M) return Use.DROP
        return if (sinceGpsS == null || sinceGpsS > PRECISE_HOLD_S) Use.ROUGH else Use.DROP
    }

    /** Walking pace: how far a phone may have moved since a position was taken, for the honest circle around an old one. */
    const val DRIFT_M_PER_S = 3.0

    /**
     * The accuracy to claim for a position [ageS] old: a 25-min-old ±10 m fix is not ±10 m any more. Grows at walking
     * pace, never below the reported accuracy, capped at [ROUGH_MAX_M].
     */
    fun agedAccuracy(accM: Double, ageS: Long): Double = maxOf(accM, ageS.coerceAtLeast(0L) * DRIFT_M_PER_S).coerceAtMost(ROUGH_MAX_M)

    /** A rough position older than this is no position at all. */
    fun roughExpired(ageS: Long): Boolean = ageS > LAST_KNOWN_MAX_S

    /** "rough position ±800 m (network)" / "last known position, 12 min ago (±1.2 km)". */
    fun roughStatus(accM: Double, source: String?, ageS: Long): String {
        val acc = "±" + fmtDistUnit(accM)
        return if (ageS >= 120) "last known position, ${ageS / 60} min ago ($acc)"
        else "rough position $acc" + (if (source.isNullOrBlank()) "" else " ($source)")
    }

    /**
     * What to show while no position has arrived. Says what is being waited for and what you can do about it.
     * @param locationOn Android's Location toggle.
     * @param networkLocation a network location provider exists and is enabled (GrapheneOS: off unless turned on).
     * @param satsUsed / satsSeen from GnssStatus, null before the first report.
     * @param waitingS seconds since the scan started.
     */
    fun waitingStatus(locationOn: Boolean, networkLocation: Boolean, satsUsed: Int?, satsSeen: Int?, waitingS: Long): String {
        if (!locationOn) return "no position: Location is turned off in Settings"
        val sats = when {
            satsSeen == null -> if (waitingS >= 20) "no satellites reported yet" else null
            satsSeen == 0 -> "no satellites in view"
            else -> "$satsUsed/$satsSeen satellites"
        }
        val hint = when {
            waitingS < 20 -> null
            satsSeen != null && satsSeen > 0 && (satsUsed ?: 0) >= 4 -> "a fix is close"
            networkLocation -> "GPS needs open sky; network location will fill in indoors"
            else -> "GPS needs open sky (network location is off on this phone, so nothing arrives indoors)"
        }
        return listOfNotNull("waiting for GPS", sats, hint).joinToString(" · ")
    }
}
