package com.k.airscope

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

object Geo {
    private const val R = 6_371_000.0

    fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dp = p2 - p1
        val dl = Math.toRadians(lon2 - lon1)
        val a = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * R * atan2(sqrt(a), sqrt(1 - a))
    }

    /** Initial bearing from point 1 to point 2, degrees clockwise from north (0..360). */
    fun bearingDeg(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dl = Math.toRadians(lon2 - lon1)
        val y = sin(dl) * cos(p2)
        val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return (Math.toDegrees(atan2(y, x)) + 360) % 360
    }

    /** Smallest absolute difference between two headings (0..180). */
    fun angleDiff(a: Double, b: Double): Double {
        val d = abs((a - b) % 360)
        return if (d > 180) 360 - d else d
    }

    private val CARD = mapOf(
        "N" to 0.0, "NNE" to 22.5, "NE" to 45.0, "ENE" to 67.5, "E" to 90.0, "ESE" to 112.5, "SE" to 135.0, "SSE" to 157.5,
        "S" to 180.0, "SSW" to 202.5, "SW" to 225.0, "WSW" to 247.5, "W" to 270.0, "WNW" to 292.5, "NW" to 315.0, "NNW" to 337.5,
    )

    /** OSM "direction" tag -> degrees: "270", "45;90" (first), "45-90" (middle), "NE". */
    fun parseDirection(s: String?): Double? {
        val t = s?.trim()?.uppercase(java.util.Locale.US)?.split(';')?.firstOrNull()?.trim() ?: return null
        CARD[t]?.let { return it }
        val range = Regex("^(\\d+(?:\\.\\d+)?)\\s*-\\s*(\\d+(?:\\.\\d+)?)$").find(t)
        if (range != null) {
            val a = range.groupValues[1].toDouble(); var b = range.groupValues[2].toDouble()
            if (b < a) b += 360.0
            return ((a + b) / 2) % 360
        }
        return t.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { ((it % 360) + 360) % 360 }
    }

    fun cardinal(deg: Double): String {
        val names = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
        return names[(((deg % 360) + 360) % 360 / 45 + 0.5).toInt() % 8]
    }

    private val CARD16 = arrayOf("N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE", "S", "SSW", "SW", "WSW", "W", "WNW", "NW", "NNW")

    fun cardinal16(deg: Double): String = CARD16[(((deg % 360) + 360) % 360 / 22.5 + 0.5).toInt() % 16]

    /** Signed difference b - a in -180..180 (positive = b is clockwise / to the right of a). */
    fun signedDiff(a: Double, b: Double): Double = ((b - a) % 360 + 540) % 360 - 180
}

/**
 * Pure heading math (unit-tested): which way the phone is "looking", how sure we are,
 * and turn-by-turn guidance toward a device.
 */
object HeadingMath {
    /**
     * Look direction (deg clockwise from the matrix's north) from a 3x3 row-major device->world rotation matrix
     * (SensorManager.getRotationMatrixFromVector). Phone flat: where the top edge points. Phone upright:
     * where the back camera points. In between (normal hand-held tilt) both agree and are blended.
     */
    fun lookAzimuth(r: FloatArray): Double? {
        val up = r[8].toDouble() // world-up component of the screen normal: +-1 flat, 0 upright
        val wTop = (up * up).coerceIn(0.0, 1.0)
        val wCam = 1 - wTop
        var e = 0.0; var n = 0.0
        val hTop = kotlin.math.hypot(r[1].toDouble(), r[4].toDouble())
        if (hTop > 0.05) { e += wTop * r[1] / hTop; n += wTop * r[4] / hTop }
        val hCam = kotlin.math.hypot(r[2].toDouble(), r[5].toDouble())
        if (hCam > 0.05) { e -= wCam * r[2] / hCam; n -= wCam * r[5] / hCam }
        if (kotlin.math.hypot(e, n) < 1e-3) return null
        return (Math.toDegrees(atan2(e, n)) + 360) % 360
    }

    /** Heading accuracy (deg) from an Android sensor accuracy status (3 high .. 0 unreliable). */
    fun accuracyFromStatus(status: Int): Double = when (status) {
        3 -> 10.0
        2 -> 20.0
        1 -> 35.0
        else -> 60.0
    }

    /** True when the measured magnetic field strength (uT) is far from Earth's field here: metal/magnets nearby. */
    fun interference(measuredUt: Double, expectedUt: Double): Boolean =
        expectedUt > 1 && abs(measuredUt / expectedUt - 1) > 0.25

    /** Rough GPS course accuracy (deg) from speed and position error over ~1 s of travel. */
    fun courseAccuracy(speed: Double, posErrM: Double): Double =
        if (speed < 0.5) 180.0 else Math.toDegrees(atan2(posErrM.coerceIn(0.5, 10.0) * 0.35, speed)).coerceIn(1.0, 90.0)

    /** Smoothing factor: follows quick turns immediately, steadies the needle when you hold still. */
    fun smoothAlpha(rateDegPerS: Double, dt: Double): Double {
        val tau = when {
            rateDegPerS > 90 -> 0.04
            rateDegPerS > 30 -> 0.10
            rateDegPerS > 8 -> 0.22
            else -> 0.45
        }
        return 1 - kotlin.math.exp(-dt / tau)
    }

    /** Circular blend from prev toward next by a (0..1). */
    fun blend(prev: Double, next: Double, a: Double): Double = (prev + Geo.signedDiff(prev, next) * a + 360) % 360

    /** "turn right 40°" style guidance from where you're facing to a target bearing. */
    fun turn(bearing: Double, facing: Double, accDeg: Double): String {
        val d = Geo.signedDiff(facing, bearing)
        val tol = maxOf(8.0, accDeg * 0.8).coerceAtMost(30.0)
        return when {
            abs(d) <= tol -> "▲ dead ahead"
            abs(d) >= 180 - tol -> "▼ behind you: turn around"
            d > 0 -> "↻ turn right ${Math.round(d)}°"
            else -> "↺ turn left ${Math.round(-d)}°"
        }
    }

    /** Clock position (12 = straight ahead) of a bearing relative to your direction of travel. */
    fun clock(bearing: Double, travel: Double): Int {
        val d = ((bearing - travel) % 360 + 360) % 360
        val h = Math.round(d / 30).toInt() % 12
        return if (h == 0) 12 else h
    }
}

/**
 * A mapped surveillance node from OpenStreetMap (DeFlock tagging for ALPRs). Since v3.6 also CCTV ("camera"),
 * traffic cameras, speed cameras, guard posts and police stations, statewide (see [Statewide]).
 */
data class Alpr(
    val id: Long,
    val lat: Double,
    val lon: Double,
    val type: String, // "ALPR", "gunshot_detector", "speed_camera", "traffic", "camera", "guard", "police_station"
    val manufacturer: String?,
    val operator: String?,
    val direction: String?,
    val name: String? = null,
) {
    /** Raises a camera alert (the rest is map and list only). */
    val alerts: Boolean get() = type in Statewide.ALERT_TYPES
    /** Counts as a camera for the status line ("2 cameras within 500 m"): the kinds the app alerts on, not CCTV. */
    val countsAsCamera: Boolean get() = type == "ALPR" || type == "speed_camera"

    fun kindLabel() = Statewide.typeLabel(type)

    fun title(): String = when (type) {
        "gunshot_detector" -> (manufacturer?.let { "$it " } ?: "") + "gunshot detector (mapped)"
        "ALPR" -> if (manufacturer != null) "$manufacturer ALPR (mapped)" else "ALPR camera (mapped)"
        "police_station" -> (name ?: "Police station") + " (mapped)"
        "speed_camera" -> "Speed camera (mapped)"
        "traffic" -> "Traffic camera (mapped)"
        "guard" -> "Guard post (mapped)"
        else -> (if (operator != null) "$operator camera" else "Camera (CCTV)") + " (mapped)"
    }
}

class AlprHit(val alpr: Alpr, val dist: Double, val bearing: Double)

object AlprLogic {
    const val RADIUS_M = 8_000
    const val REFETCH_MOVE_M = 4_000.0

    /** Overpass servers, tried in this order. The ALPR download and the diagnostics network test share this list. */
    val OVERPASS_HOSTS = listOf("https://overpass-api.de", "https://overpass.kumi.systems")

    /**
     * What the diagnostics test fetches from each Overpass server: the smallest real query on the same
     * `/api/interpreter` path the ALPR download uses. (`/api/status` is not the right probe: overpass.kumi.systems
     * answers it with HTTP 500 while serving queries fine, which would call the fallback dead exactly when it is
     * the server doing the work.)
     */
    fun probeUrl(host: String) = "$host/api/interpreter?data=" +
        java.net.URLEncoder.encode("[out:json][timeout:5];node(1);out;", "UTF-8")

    /** One server probe for the diagnostics network test: null error = it answered. */
    class Probe(val url: String, val ms: Long, val bytes: Int, val error: String?) {
        val host: String get() = url.removePrefix("https://").removePrefix("http://").substringBefore('/')
        /** "20 KB", or "634 B" for a tiny answer (so a small reply never reads as "0 KB"). */
        val size: String get() = if (bytes >= 1024) "${bytes / 1024} KB" else "$bytes B"
    }

    /**
     * The diagnostics line for one service probed on one or more servers, in order: reachable when any answered.
     * When only a fallback answered it says so instead of "FAILED", since that is the server the app will use.
     * (A tiny probe query shows the server answers, not that every query will succeed.)
     */
    fun probeLine(probes: List<Probe>): Pair<Boolean, String> {
        val ok = probes.firstOrNull { it.error == null }
        val failed = { p: Probe -> "${p.host} failed after ${p.ms} ms: ${p.error}" }
        return when {
            ok == null && probes.size == 1 -> false to "FAILED after ${probes[0].ms} ms: ${probes[0].error}"
            ok == null -> false to "FAILED: " + probes.joinToString("; ") { failed(it) }
            ok === probes.first() -> true to "OK in ${ok.ms} ms (${ok.size})"
            else -> true to "OK via fallback ${ok.host} in ${ok.ms} ms (main server " +
                probes.takeWhile { it !== ok }.joinToString("; ") { failed(it) } + ")"
        }
    }

    fun overpassQuery(lat: Double, lon: Double, radius: Int = RADIUS_M): String {
        val c = String.format(java.util.Locale.US, "%d,%.6f,%.6f", radius, lat, lon)
        return "[out:json][timeout:25];(" +
            "node[\"man_made\"=\"surveillance\"][\"surveillance:type\"=\"ALPR\"](around:$c);" +
            "node[\"man_made\"=\"surveillance\"][\"surveillance:type\"=\"gunshot_detector\"](around:$c);" +
            ");out body;"
    }

    /**
     * An Overpass answer must be a JSON object. A proxy or an overloaded server can answer HTTP 200 with an HTML
     * page ("<!DOCTYPE html>…", "<html>…") or plain text; that is a failed download, not data, and must never reach
     * the parser (which throws on it). Returns null when the body is fine, otherwise a short reason for the log.
     */
    fun notJsonReason(body: String): String? {
        val t = body.trimStart()
        if (t.startsWith("{")) return null
        val head = t.take(40).replace('\n', ' ')
        return if (t.isEmpty()) "empty answer" else "not JSON (starts with \"$head\")"
    }

    fun parse(json: String): List<Alpr> {
        val root = MiniJson.parse(json) as? Map<*, *> ?: return emptyList()
        val els = root["elements"] as? List<*> ?: return emptyList()
        return els.mapNotNull { e ->
            val m = e as? Map<*, *> ?: return@mapNotNull null
            val lat = (m["lat"] as? Number)?.toDouble() ?: return@mapNotNull null
            val lon = (m["lon"] as? Number)?.toDouble() ?: return@mapNotNull null
            val tags = m["tags"] as? Map<*, *> ?: emptyMap<String, Any>()
            Alpr(
                id = (m["id"] as? Number)?.toLong() ?: 0L, lat = lat, lon = lon,
                type = tags["surveillance:type"] as? String ?: "ALPR",
                manufacturer = tags["manufacturer"] as? String ?: tags["brand"] as? String,
                operator = tags["operator"] as? String,
                direction = (tags["direction"] ?: tags["camera:direction"])?.toString(),
                name = Statewide.clean(tags["name"] as? String),
            )
        }
    }

    fun hits(list: List<Alpr>, lat: Double, lon: Double, maxM: Double = 2_000.0): List<AlprHit> =
        list.map { AlprHit(it, Geo.distanceM(lat, lon, it.lat, it.lon), Geo.bearingDeg(lat, lon, it.lat, it.lon)) }
            .filter { it.dist <= maxM }
            .sortedBy { it.dist }

    /** Driving: alert ~25 s before reaching it (400-1200 m) when it's ahead. Walking/standing: within 150 m. */
    fun shouldAlert(h: AlprHit, speedMs: Double?, courseDeg: Double?): Boolean {
        val moving = speedMs != null && speedMs >= 3.0 && courseDeg != null
        val reach = if (moving) (speedMs!! * 25).coerceIn(400.0, 1200.0) else 150.0
        return if (moving) h.dist <= reach && Geo.angleDiff(h.bearing, courseDeg!!) <= 40 else h.dist <= reach
    }
}
