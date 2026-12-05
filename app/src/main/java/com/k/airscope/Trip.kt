package com.k.airscope

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The trip report: what happened during a scan session, in plain words, built from what the engine already keeps
 * (nothing new is collected). Counts and "unknown", never guesses. Pure Kotlin; the engine builds the [Input] on its
 * thread when a scan stops (or on demand), the app shows the [Report] as a card and a notification.
 */
object Trip {
    /** One device heard this session (a copy; the live Device stays on the engine thread). */
    class Row(
        val title: String, val kind: Kind, val category: Category, val sightings: Int, val score: Int,
        val secTags: List<String>, val followM: Double,
        /** Days this device has ever been seen (1 = first time ever); 0 = random address, so it can't be told apart across days. */
        val daysSeen: Int,
        /** Wi-Fi security grade A..F, null for anything that is not a network. */
        val grade: Char?,
        val placeNote: String = "",
        val bleTracker: Boolean = false,
    )

    class Camera(val title: String, val time: Long, val distM: Double)

    /** A marked place you spent time at this session. */
    class Stop(val name: String, val minutes: Int)

    class Input(
        val start: Long, val end: Long,
        /** Metres covered by the GPS track; null when there was no usable fix. */
        val distanceM: Double?,
        val rows: List<Row>, val events: List<SecurityEvent>, val cameras: List<Camera>, val places: List<Stop>,
        /** True while the scan is still running ("so far"). */
        val live: Boolean = false,
    )

    class Report(val start: Long, val end: Long, val headline: String, val text: String, val live: Boolean) {
        val minutes: Int get() = ((end - start) / 60_000L).toInt()
    }

    /** Scan session long enough, or with something heard, to be worth a report at all. */
    fun worthIt(i: Input): Boolean = i.rows.isNotEmpty() || i.end - i.start >= 60_000L

    private fun plural(n: Int, one: String, many: String = one + "s") = "$n " + if (n == 1) one else many

    fun duration(ms: Long): String {
        val m = (ms / 60_000L).toInt()
        return when {
            m < 1 -> "under a minute"
            m < 60 -> "$m min"
            m % 60 == 0 -> "${m / 60} h"
            else -> "${m / 60} h ${m % 60} min"
        }
    }

    /** The one line a notification shows. */
    fun headline(i: Input): String {
        val parts = ArrayList<String>()
        parts += duration(i.end - i.start)
        i.distanceM?.let { if (it >= 100) parts += fmtDistUnit(it) }
        parts += plural(i.rows.size, "device")
        val followed = i.rows.filter { "following" in it.secTags }
        if (followed.isNotEmpty()) parts += "${followed.size} followed you" else parts += "nothing followed you"
        if (i.cameras.isNotEmpty()) parts += plural(i.cameras.size, "camera") + " passed"
        val threats = i.rows.count { "attack-tool" in it.secTags || "evil-twin" in it.secTags }
        if (threats > 0) parts += plural(threats, "security finding")
        return parts.joinToString(" · ")
    }

    fun build(i: Input): Report = Report(i.start, i.end, headline(i), text(i), i.live)

    fun text(i: Input): String = buildString {
        val day = SimpleDateFormat("EEE d MMM", Locale.US)
        val tf = SimpleDateFormat("HH:mm", Locale.US)
        appendLine((if (i.live) "Trip so far · " else "Trip · ") + day.format(Date(i.start)) + ", " + tf.format(Date(i.start)) + "–" + tf.format(Date(i.end)) +
            " (" + duration(i.end - i.start) + ")")
        appendLine(when {
            i.distanceM == null -> "Distance: unknown (no GPS fix during this trip)"
            i.distanceM < 100 -> "Distance: you stayed put (under 100 m)"
            else -> "Distance: about " + fmtDistUnit(i.distanceM) + " by GPS"
        })
        if (i.places.isNotEmpty()) appendLine("Places: " + i.places.sortedByDescending { it.minutes }.joinToString(", ") { "${it.name} ${it.minutes} min" })

        // Devices
        appendLine()
        val rows = i.rows
        if (rows.isEmpty()) {
            appendLine("Devices: none heard.")
        } else {
            val byCat = rows.groupingBy { it.category }.eachCount()
            appendLine("Devices: ${rows.size} heard · " + Category.values().filter { (byCat[it] ?: 0) > 0 }
                .joinToString(", ") { "${byCat[it]} ${it.label.lowercase(Locale.US)}" })
            val tracked = rows.count { it.daysSeen > 0 }
            val firstEver = rows.count { it.daysSeen == 1 }
            val known = rows.count { it.daysSeen >= 2 }
            if (tracked > 0) appendLine("  $firstEver never seen before, $known seen on earlier days" +
                (if (rows.size > tracked) "; ${rows.size - tracked} use random addresses, so AirScope can't tell if it knew them" else ""))
            val back = rows.filter { it.sightings >= 2 }.sortedByDescending { it.sightings }
            if (back.isNotEmpty()) appendLine("  Came back after a 3+ min gap: " + back.take(4).joinToString(", ") { "${it.title.take(28)} (${it.sightings}×)" } +
                (if (back.size > 4) " and ${back.size - 4} more" else ""))
        }

        // Followed you
        appendLine()
        val followed = rows.filter { "following" in it.secTags }.sortedByDescending { it.followM }
        val withYou = rows.filter { it.followM >= 2000 && "following" !in it.secTags }
        when {
            followed.isNotEmpty() -> {
                appendLine("Followed you: " + plural(followed.size, "device"))
                for (r in followed.take(5)) appendLine("  • ${r.title.take(32)} · ${r.category.short} · with you for ${fmtDistUnit(r.followM)} · score ${r.score}")
                appendLine("  A device that stays close while you cover ground. Could be a passenger's, your own, or hidden: mark yours as trusted.")
            }
            withYou.size >= 5 -> appendLine("Followed you: nothing flagged. ${withYou.size} devices moved with you at once (a bus, train or group), which is not following.")
            withYou.isNotEmpty() -> appendLine("Followed you: nothing flagged. ${plural(withYou.size, "device")} moved with you, not enough on its own to call it following.")
            else -> appendLine("Followed you: nothing.")
        }
        val trackers = rows.filter { it.bleTracker }
        if (trackers.isNotEmpty()) appendLine("  Trackers heard: ${trackers.size} (" + trackers.take(4).joinToString(", ") { it.title.take(24) } + ")" +
            if (trackers.none { "following" in it.secTags }) "; none stayed with you." else ".")

        // Security
        appendLine()
        val attack = rows.filter { "attack-tool" in it.secTags }
        val twins = rows.filter { "evil-twin" in it.secTags }
        val newHere = rows.filter { "new-here" in it.secTags || it.placeNote.isNotBlank() }
        val events = i.events.filter { it.time >= i.start }
        if (attack.isEmpty() && twins.isEmpty() && newHere.isEmpty() && events.isEmpty()) appendLine("Security: nothing to report.")
        else {
            appendLine("Security:")
            for (r in attack) appendLine("  • Attack / audit tool: ${r.title.take(40)} (score ${r.score})")
            for (r in twins) appendLine("  • Possible evil twin: ${r.title.take(40)} (score ${r.score})")
            for (r in newHere) appendLine("  • New at a marked place: ${r.title.take(40)}" + (if (r.placeNote.isNotBlank()) " · ${r.placeNote}" else ""))
            val byKind = events.groupingBy { it.kind }.eachCount()
            for ((k, n) in byKind) appendLine("  • " + when (k) {
                "BLE-SPAM" -> "Bluetooth pairing spam"
                "WIFI-DISRUPT" -> "Wi-Fi disruption (indicator, not proof)"
                else -> k
            } + if (n > 1) " ×$n" else "")
        }

        // Networks
        val nets = rows.filter { it.grade != null }
        if (nets.isNotEmpty()) {
            appendLine()
            val byGrade = nets.groupingBy { it.grade!! }.eachCount().toSortedMap()
            appendLine("Networks: ${nets.size} · grades " + byGrade.entries.joinToString(", ") { "${it.key} ${it.value}" })
            val open = nets.count { it.grade == 'F' }
            val weak = nets.count { it.grade == 'D' }
            if (open + weak > 0) appendLine("  $open open, $weak outdated (WEP): don't send anything private over those.")
        }

        // Cameras
        appendLine()
        if (i.cameras.isEmpty()) appendLine("Cameras passed: none alerted" + (if (i.distanceM == null) " (no GPS, so mapped cameras could not be checked)" else "") + ".")
        else {
            appendLine("Cameras passed: ${i.cameras.size}")
            for (c in i.cameras.take(8)) appendLine("  • ${tf.format(Date(c.time))} ${c.title} · ${fmtDistUnit(c.distM)}")
            if (i.cameras.size > 8) appendLine("  …and ${i.cameras.size - 8} more")
        }

        appendLine()
        append("Passive observation only: what broadcast nearby, counted. Distances and positions are estimates; \"unknown\" means AirScope could not tell.")
    }
}

/**
 * Metres covered along the GPS track. A step counts only once you are clearly away from the last anchor (10 m plus
 * the fix's error), so GPS jitter while standing still adds nothing; a long walk or drive adds up fix by fix.
 */
class Odometer {
    var metres = 0.0
        private set
    var fixes = 0
        private set
    private var aLat = 0.0
    private var aLon = 0.0

    fun reset() { metres = 0.0; fixes = 0 }

    fun add(lat: Double, lon: Double, accM: Double) {
        if (accM > 100) return
        if (fixes++ == 0) { aLat = lat; aLon = lon; return }
        val moved = Geo.distanceM(aLat, aLon, lat, lon)
        if (moved >= 10.0 + accM) { metres += moved; aLat = lat; aLon = lon }
    }

    /** Null until a usable fix came in. */
    val distanceOrNull: Double? get() = if (fixes == 0) null else metres
}
