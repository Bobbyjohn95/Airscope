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
        val secTags: List<String>,
        /** Metres it stayed close while you covered ground, in the current continuous stretch (resets after a 45 s gap). */
        val followM: Double,
        /**
         * Days this device has ever been seen, counting today: 1 = first seen today, 2+ = known from earlier days,
         * 0 = random address (can't be told apart across days), -1 = fixed address but heard too briefly to be checked.
         */
        val daysSeen: Int,
        /** Wi-Fi security grade A..F, null for anything that is not a network. */
        val grade: Char?,
        val placeNote: String = "",
        val bleTracker: Boolean = false,
        /** Farthest apart two of its sightings began (m). */
        val spreadM: Double = 0.0,
        /** Marked as yours (trusted) or ignored: never "moved with you". */
        val yours: Boolean = false,
        /** Gear that stays put (networks, cameras/IoT, beacons): never counted as moving with you. */
        val fixedGear: Boolean = false,
    )

    class Camera(val title: String, val time: Long, val distM: Double)

    /** A marked place you spent time at this session. */
    class Stop(val name: String, val minutes: Int)

    class Input(
        val start: Long, val end: Long,
        /** Metres covered by the GPS track; null when there was no usable fix (so nothing about movement is known). */
        val distanceM: Double?,
        val rows: List<Row>, val events: List<SecurityEvent>, val cameras: List<Camera>, val places: List<Stop>,
        /** True while the scan is still running ("so far"). */
        val live: Boolean = false,
        /** Mapped-camera alerts were on for this trip. */
        val cameraAlerts: Boolean = true,
        /** The mapped-camera data was ever loaded (downloaded or from the phone's cache); false = nothing could be checked. */
        val cameraMap: Boolean = true,
        /** How many devices were heard in all (the rows may be a capped list). */
        val heard: Int = rows.size,
    )

    class Report(val start: Long, val end: Long, val headline: String, val text: String, val live: Boolean) {
        val minutes: Int get() = ((end - start) / 60_000L).toInt()
    }

    /** Scan session long enough, or with something heard, to be worth a report at all. */
    fun worthIt(i: Input): Boolean = i.heard > 0 || i.end - i.start >= 60_000L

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

    /** Devices the app flagged as following you (3+ appearances far apart, no crowd). */
    private fun followed(i: Input) = i.rows.filter { "following" in it.secTags }.sortedByDescending { it.spreadM }
    /** Trackers that rode along for a stretch (the app alerts on these at 400 m). */
    private fun ridingTrackers(i: Input) = i.rows.filter { it.bleTracker && !it.yours && it.followM > 400 }.sortedByDescending { it.followM }
    /** Other people's mobile devices that moved with you a long way (passengers, a bus, your own unmarked gear). */
    private fun withYou(i: Input) = i.rows.filter { it.kind == Kind.BLE && !it.yours && !it.fixedGear && !it.bleTracker && "following" !in it.secTags && it.followM > 2000 }
    private fun securityCount(i: Input): Int =
        i.rows.count { "attack-tool" in it.secTags || "evil-twin" in it.secTags || isNewHere(it) } + i.events.count { it.time >= i.start }
    private fun isNewHere(r: Row) = "new-here" in r.secTags || r.placeNote.startsWith("Never seen")

    /** The one line a notification shows. */
    fun headline(i: Input): String {
        val parts = ArrayList<String>()
        parts += duration(i.end - i.start)
        i.distanceM?.let { if (it >= 100) parts += fmtDistUnit(it) }
        parts += plural(i.heard, "device")
        val f = followed(i).size; val tr = ridingTrackers(i).size
        parts += when {
            f > 0 -> "$f followed you"
            tr > 0 -> plural(tr, "tracker") + " moved with you"
            i.distanceM == null -> "following unknown (no GPS)"
            i.distanceM < StatusLine.SETTLED_M -> "too short to judge following"
            else -> "nothing followed you"
        }
        if (i.cameras.isNotEmpty()) parts += plural(i.cameras.size, "camera alert")
        val sec = securityCount(i)
        if (sec > 0) parts += plural(sec, "security finding")
        return parts.joinToString(" · ")
    }

    fun build(i: Input): Report = Report(i.start, i.end, headline(i), text(i), i.live)

    fun text(i: Input): String = buildString {
        val day = SimpleDateFormat("EEE d MMM", Locale.US)
        val tf = SimpleDateFormat("HH:mm", Locale.US)
        appendLine((if (i.live) "Trip so far · " else "Trip · ") + day.format(Date(i.start)) + ", " + tf.format(Date(i.start)) + "–" + tf.format(Date(i.end)) +
            " (" + duration(i.end - i.start) + ")")
        val noGps = i.distanceM == null
        appendLine(when {
            noGps -> "Distance: unknown (no precise GPS fix during this trip)"
            i.distanceM!! < 100 -> "Distance: you stayed put (under 100 m)"
            else -> "Distance: about " + fmtDistUnit(i.distanceM) + " by GPS"
        })
        if (i.places.isNotEmpty()) appendLine("Places: " + i.places.sortedByDescending { it.minutes }.joinToString(", ") { "${it.name} ${it.minutes} min" })

        // Devices
        appendLine()
        val rows = i.rows
        if (i.heard == 0) {
            appendLine("Devices: none heard.")
        } else {
            val byCat = rows.groupingBy { it.category }.eachCount()
            appendLine("Devices: ${i.heard} heard · " + Category.values().filter { (byCat[it] ?: 0) > 0 }
                .joinToString(", ") { "${it.label.lowercase(Locale.US)} ${byCat[it]}" })
            val today = rows.count { it.daysSeen == 1 }
            val known = rows.count { it.daysSeen >= 2 }
            val random = rows.count { it.daysSeen == 0 }
            val brief = rows.count { it.daysSeen < 0 }
            if (today + known > 0) {
                val cant = ArrayList<String>()
                if (random > 0) cant += "$random use random addresses"
                if (brief > 0) cant += "$brief were heard too briefly to check"
                appendLine("  $today first heard today, $known known from earlier days" + (if (cant.isNotEmpty()) "; " + cant.joinToString(", ") + ", so AirScope can't tell about those" else ""))
            }
            val back = rows.filter { it.sightings >= 2 }.sortedByDescending { it.sightings }
            if (back.isNotEmpty()) appendLine("  Came back after a 3+ min gap: " + back.take(4).joinToString(", ") { "${it.title.take(28)} (${it.sightings}×)" } +
                (if (back.size > 4) " and ${back.size - 4} more" else ""))
        }

        // Followed you
        appendLine()
        val followed = followed(i)
        val riding = ridingTrackers(i)
        val withYou = withYou(i)
        when {
            noGps -> appendLine("Followed you: unknown. Without a GPS fix AirScope can't tell what moved with you.")
            followed.isNotEmpty() -> {
                appendLine("Followed you: " + plural(followed.size, "device"))
                for (r in followed.take(5)) appendLine("  • ${r.title.take(32)} · ${r.category.short} · appeared ${r.sightings}× up to ${fmtDistUnit(r.spreadM)} apart · score ${r.score}")
                appendLine("  Showed up again wherever you went. Could be a passenger's, your own, or hidden: mark yours as trusted.")
            }
            riding.isNotEmpty() -> appendLine("Followed you: no device showed up again across places, but see the tracker line below.")
            withYou.size >= 5 -> appendLine("Followed you: nothing flagged. ${withYou.size} devices moved with you at once (a bus, train or group), which is not following.")
            withYou.isNotEmpty() -> appendLine("Followed you: nothing flagged. ${plural(withYou.size, "device")} moved with you (" + withYou.take(3).joinToString(", ") { it.title.take(24) } + "): a passenger's or your own, not enough on its own to call it following.")
            i.distanceM != null && i.distanceM < StatusLine.SETTLED_M -> appendLine("Followed you: too short a trip to judge (the app needs about 2 km with a device turning up along the way).")
            else -> appendLine("Followed you: nothing.")
        }
        val trackers = rows.filter { it.bleTracker }
        if (trackers.isNotEmpty()) {
            appendLine("  Trackers heard: ${trackers.size} (" + trackers.take(4).joinToString(", ") { it.title.take(24) } + (if (trackers.size > 4) ", …" else "") + ")")
            for (r in riding.take(4)) appendLine("  • ${r.title.take(32)} moved with you for ${fmtDistUnit(r.followM)}" + (if (r.yours) "" else " · score ${r.score}: if it isn't yours, look for it"))
            if (riding.isEmpty() && !noGps && trackers.none { "following" in it.secTags }) appendLine("  None of them moved with you for more than 400 m.")
        }

        // Security
        appendLine()
        val attack = rows.filter { "attack-tool" in it.secTags }
        val twins = rows.filter { "evil-twin" in it.secTags }
        val newHere = rows.filter { isNewHere(it) }
        val events = i.events.filter { it.time >= i.start }
        if (attack.isEmpty() && twins.isEmpty() && newHere.isEmpty() && events.isEmpty()) appendLine("Security: nothing to report.")
        else {
            appendLine("Security: " + plural(attack.size + twins.size + newHere.size + events.size, "finding"))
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

        // Networks (access points: a mesh or dual-band network shows up more than once)
        val nets = rows.filter { it.grade != null }
        if (nets.isNotEmpty()) {
            appendLine()
            val byGrade = nets.groupingBy { it.grade!! }.eachCount().toSortedMap()
            appendLine("Wi-Fi access points: ${nets.size} · grades " + byGrade.entries.joinToString(", ") { "${it.key} ${it.value}" })
            val open = nets.count { it.grade == 'F' }
            val weak = nets.count { it.grade == 'D' }
            val bad = listOfNotNull(if (open > 0) "$open open" else null, if (weak > 0) "$weak weak (WEP, old WPA, or WPS on)" else null)
            if (bad.isNotEmpty()) appendLine("  " + bad.joinToString(", ") + ": don't send anything private over those.")
        }

        // Cameras
        appendLine()
        when {
            !i.cameraAlerts -> appendLine("Mapped cameras: alerts were off for this trip (MORE → Mapped ALPR alerts).")
            !i.cameraMap && i.cameras.isEmpty() && !noGps -> appendLine(if (i.live) "Mapped cameras: unknown (no camera map data yet, so nothing has been checked)."
                else "Mapped cameras: unknown (no camera map data was available, not even a saved copy, so nothing was checked).")
            i.cameras.isEmpty() -> appendLine("Mapped cameras: no alert" + (if (noGps) " (no GPS fix, so the map could not be checked)" else " within range of your track") + ".")
            else -> {
                appendLine("Mapped cameras alerted: ${i.cameras.size} (ahead or nearby at the time; you may have turned off before reaching one)")
                for (c in i.cameras.take(8)) appendLine("  • ${tf.format(Date(c.time))} ${c.title} · ${fmtDistUnit(c.distM)}")
                if (i.cameras.size > 8) appendLine("  …and ${i.cameras.size - 8} more")
            }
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
