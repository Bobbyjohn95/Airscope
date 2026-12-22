package com.k.airscope

import java.util.Locale

/**
 * Statewide surveillance data (K, 2026-12-22: "scan all of Georgia for more of everything"). Pure Kotlin.
 *
 * Everything OpenStreetMap has mapped inside Georgia's bounding box, not only the 8 km around the fix: every
 * `man_made=surveillance` node (ALPR, gunshot detectors, CCTV, traffic cameras, ...), `highway=speed_camera`
 * and `amenity=police` (stations). Same Overpass servers and query path as the live 8 km download (no new host),
 * fetched as a grid of cells so one slow cell cannot sink the lot, kept on the phone as one tab-separated file.
 *
 * Honest limits: this is what volunteers mapped, nothing more; a street with no marker is not a street with no
 * camera. Only ALPR, gunshot detectors and speed cameras alert; the rest is shown on the map and in the list.
 */
object Statewide {
    /** Georgia (US): south, west, north, east. A little of Alabama, Florida, Tennessee and the Carolinas rides along. */
    val GA_BBOX = doubleArrayOf(30.35, -85.61, 35.01, -80.84)
    const val GRID = 3
    /** Refresh when older than this (OpenStreetMap changes slowly; a week keeps the file honest without churn). */
    const val MAX_AGE_MS = 7 * 24 * 3_600_000L
    const val FILE = "statewide.tsv"

    /** Types that raise a camera alert; everything else is map-only. */
    val ALERT_TYPES = setOf("ALPR", "gunshot_detector", "speed_camera")

    /** The grid cells (south, west, north, east), west-to-east then south-to-north. */
    fun cells(bbox: DoubleArray = GA_BBOX, n: Int = GRID): List<DoubleArray> {
        val (s, w, nn, e) = bbox
        val dLat = (nn - s) / n; val dLon = (e - w) / n
        val out = ArrayList<DoubleArray>()
        for (i in 0 until n) for (j in 0 until n) out += doubleArrayOf(s + i * dLat, w + j * dLon, s + (i + 1) * dLat, w + (j + 1) * dLon)
        return out
    }

    fun query(cell: DoubleArray, timeoutS: Int = 120): String {
        val b = String.format(Locale.US, "%.4f,%.4f,%.4f,%.4f", cell[0], cell[1], cell[2], cell[3])
        return "[out:json][timeout:$timeoutS][bbox:$b];(" +
            "node[\"man_made\"=\"surveillance\"];" +
            "node[\"highway\"=\"speed_camera\"];" +
            "node[\"amenity\"=\"police\"];" +
            ");out body qt;"
    }

    /** OSM tags -> our type string. */
    fun typeOf(tags: Map<*, *>): String? {
        val mm = tags["man_made"] as? String
        if (mm == "surveillance") {
            val st = tags["surveillance:type"] as? String
            return when {
                st == "ALPR" -> "ALPR"
                st == "gunshot_detector" -> "gunshot_detector"
                st == "guard" -> "guard"
                (tags["surveillance:zone"] as? String) == "traffic" -> "traffic"
                else -> "camera"
            }
        }
        if (tags["highway"] == "speed_camera") return "speed_camera"
        if (tags["amenity"] == "police") return "police_station"
        return null
    }

    fun parse(json: String): List<Alpr> {
        val root = MiniJson.parse(json) as? Map<*, *> ?: return emptyList()
        val els = root["elements"] as? List<*> ?: return emptyList()
        return els.mapNotNull { e ->
            val m = e as? Map<*, *> ?: return@mapNotNull null
            val lat = (m["lat"] as? Number)?.toDouble() ?: return@mapNotNull null
            val lon = (m["lon"] as? Number)?.toDouble() ?: return@mapNotNull null
            if (!lat.isFinite() || !lon.isFinite() || lat !in -90.0..90.0 || lon !in -180.0..180.0) return@mapNotNull null
            val tags = m["tags"] as? Map<*, *> ?: emptyMap<String, Any>()
            val type = typeOf(tags) ?: return@mapNotNull null
            Alpr(
                id = (m["id"] as? Number)?.toLong() ?: 0L, lat = lat, lon = lon, type = type,
                manufacturer = clean(tags["manufacturer"] as? String ?: tags["brand"] as? String),
                operator = clean(tags["operator"] as? String),
                direction = (tags["direction"] ?: tags["camera:direction"])?.toString()?.take(40),
                name = clean(tags["name"] as? String),
            )
        }
    }

    /** Tag text is written by strangers: printable, short. */
    fun clean(s: String?): String? = s?.filter { it.code >= 32 && it != '\t' }?.trim()?.take(60)?.takeIf { it.isNotEmpty() }

    // ---------------------------------------------------------------- file format (one line per node, tab-separated)

    fun serialize(list: List<Alpr>, fetchedAt: Long): String = buildString {
        append("#statewide\t1\t").append(fetchedAt).append('\n')
        for (a in list) {
            append(a.id).append('\t').append(a.type).append('\t')
            append(String.format(Locale.US, "%.6f\t%.6f", a.lat, a.lon)).append('\t')
            append(a.manufacturer ?: "").append('\t').append(a.operator ?: "").append('\t')
            append(a.direction?.replace('\t', ' ') ?: "").append('\t').append(a.name ?: "").append('\n')
        }
    }

    class Loaded(val list: List<Alpr>, val fetchedAt: Long)

    fun deserialize(text: String): Loaded? {
        val lines = text.lineSequence().iterator()
        if (!lines.hasNext()) return null
        val head = lines.next().split('\t')
        if (head.size < 3 || head[0] != "#statewide") return null
        val at = head[2].toLongOrNull() ?: return null
        val out = ArrayList<Alpr>()
        for (l in lines) {
            if (l.isEmpty()) continue
            val f = l.split('\t')
            if (f.size < 4) continue
            val id = f[0].toLongOrNull() ?: continue
            val lat = f[2].toDoubleOrNull() ?: continue
            val lon = f[3].toDoubleOrNull() ?: continue
            out += Alpr(id, lat, lon, f[1], f.getOrNull(4)?.ifEmpty { null }, f.getOrNull(5)?.ifEmpty { null }, f.getOrNull(6)?.ifEmpty { null }, f.getOrNull(7)?.ifEmpty { null })
        }
        return Loaded(out, at)
    }

    // ---------------------------------------------------------------- lookup

    /** Nodes sorted by latitude: a window of latitudes, then exact distances. Thousands of nodes, sub-millisecond. */
    class Index(list: List<Alpr>) {
        val sorted: List<Alpr> = list.sortedBy { it.lat }
        private val lats = DoubleArray(sorted.size) { sorted[it].lat }
        val size: Int get() = sorted.size

        fun near(lat: Double, lon: Double, maxM: Double): List<Alpr> {
            if (sorted.isEmpty()) return emptyList()
            val dLat = maxM / 111_320.0
            var lo = lats.binarySearch(lat - dLat).let { if (it < 0) -it - 1 else it }
            val hi = lats.binarySearch(lat + dLat).let { if (it < 0) -it - 1 else it }
            val out = ArrayList<Alpr>()
            while (lo < hi && lo < sorted.size) {
                val a = sorted[lo++]
                if (Geo.distanceM(lat, lon, a.lat, a.lon) <= maxM) out += a
            }
            return out
        }
    }

    /** Local (8 km, fresh) wins over statewide for the same node id. */
    fun merge(local: List<Alpr>, statewide: List<Alpr>): List<Alpr> {
        if (statewide.isEmpty()) return local
        val seen = HashSet<Long>(); local.forEach { seen += it.id }
        return local + statewide.filter { seen.add(it.id) }
    }

    fun countsByType(list: List<Alpr>): Map<String, Int> = list.groupingBy { it.type }.eachCount()

    fun typeLabel(type: String, n: Int = 1): String = when (type) {
        "ALPR" -> if (n == 1) "ALPR camera" else "ALPR cameras"
        "gunshot_detector" -> if (n == 1) "gunshot detector" else "gunshot detectors"
        "speed_camera" -> if (n == 1) "speed camera" else "speed cameras"
        "traffic" -> if (n == 1) "traffic camera" else "traffic cameras"
        "police_station" -> if (n == 1) "police station" else "police stations"
        "guard" -> if (n == 1) "guard post" else "guard posts"
        else -> if (n == 1) "camera (CCTV)" else "cameras (CCTV)"
    }

    /** "1,234 mapped in Georgia: 812 ALPR cameras · 300 cameras (CCTV) · 70 police stations · … (OpenStreetMap, 3 days old)" */
    fun summary(list: List<Alpr>, fetchedAt: Long, now: Long): String {
        if (list.isEmpty()) return "No statewide data on the phone yet"
        val counts = countsByType(list).entries.sortedByDescending { it.value }
        val age = now - fetchedAt
        val ageText = when {
            age < 3_600_000L -> "just updated"
            age < 48 * 3_600_000L -> "${age / 3_600_000L} h old"
            else -> "${age / (24 * 3_600_000L)} days old"
        }
        return String.format(Locale.US, "%,d", list.size) + " mapped in Georgia: " +
            counts.joinToString(" · ") { String.format(Locale.US, "%,d %s", it.value, typeLabel(it.key, it.value)) } +
            " (OpenStreetMap, $ageText)"
    }

    fun stale(fetchedAt: Long, now: Long): Boolean = fetchedAt <= 0L || now - fetchedAt > MAX_AGE_MS
}
