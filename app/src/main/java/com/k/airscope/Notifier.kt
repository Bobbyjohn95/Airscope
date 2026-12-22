package com.k.airscope

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.app.NotificationChannelGroup
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.provider.Settings

object Notifier {
    private const val CH_SCAN = "scan"
    private const val CH_UPDATE = "updates"
    private const val CH_TRIP = "trips"
    const val EXTRA_SELECT = "select_key"
    /** The notification that opens the trip report card. */
    const val EXTRA_TRIP = "trip_report"
    const val UPDATE_ID = 900
    const val TRIP_ID = 901

    fun ensureChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_SCAN, "Background scanning", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while AirScope is scanning"; setShowBadge(false)
            },
        )
        // v3.3.2: one channel per alert kind, each with its own vibration pattern and sound (AlertTones). Android fixes
        // a channel's sound and vibration at creation (after that only the person can change them), so the choice below
        // only matters the first time; later calls just keep names and descriptions current.
        nm.createNotificationChannelGroup(NotificationChannelGroup(AlertTones.GROUP, "Alerts by kind"))
        val missing = AlertClass.values().filter { nm.getNotificationChannel(it.channel) == null }
        // The sound list is read only when a kind's channel has yet to be made (first start after the update): it is a
        // media query, and Android ignores a sound passed for a channel that already exists.
        val sounds = if (missing.isEmpty()) emptyList() else notificationSounds(ctx)
        val picks = AlertTones.spread(sounds.size)
        val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        // A kind the person had turned down or off on the old channels stays that way on its new channel.
        val oldImportance = AlertTones.RETIRED_CHANNELS.associateWith { nm.getNotificationChannel(it)?.importance }
        for (c in AlertClass.values()) {
            val inherited = oldImportance[AlertTones.retiredChannelFor(c)]
            val importance = if (c in missing && inherited != null && inherited < NotificationManager.IMPORTANCE_HIGH) inherited else NotificationManager.IMPORTANCE_HIGH
            nm.createNotificationChannel(
                NotificationChannel(c.channel, c.title, importance).apply {
                    description = c.description
                    group = AlertTones.GROUP
                    enableVibration(true)
                    vibrationPattern = c.vibration
                    val uri = picks[c.ordinal]?.let { sounds.getOrNull(it) } ?: Settings.System.DEFAULT_NOTIFICATION_URI
                    setSound(uri, attrs)
                },
            )
        }
        for (old in AlertTones.RETIRED_CHANNELS) runCatching { nm.deleteNotificationChannel(old) }
        nm.createNotificationChannel(
            NotificationChannel(CH_UPDATE, "App updates", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "New AirScope builds from GitHub"
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_TRIP, "Trip reports", NotificationManager.IMPORTANCE_LOW).apply {
                description = "A plain-words summary when a scan ends (silent)"; setShowBadge(false)
            },
        )
    }

    fun canPost(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /**
     * The phone's own notification sounds, sorted by title, so the four alert kinds can each take a different one.
     * Reads the system sound list only (no storage permission involved); any failure means "use the default".
     */
    private fun notificationSounds(ctx: Context): List<Uri> = runCatching {
        val rm = RingtoneManager(ctx).apply { setType(RingtoneManager.TYPE_NOTIFICATION) }
        val c = rm.cursor
        val out = ArrayList<Pair<String, Uri>>()
        try {
            for (i in 0 until c.count) {
                if (!c.moveToPosition(i)) break
                val title = c.getString(RingtoneManager.TITLE_COLUMN_INDEX) ?: continue
                out += title to rm.getRingtoneUri(i)
            }
        } finally { c.close() }
        out.sortedBy { it.first.lowercase() }.map { it.second }
    }.getOrDefault(emptyList())

    /** The phone's settings page for this app's notification channels (sound + vibration per alert kind). */
    fun alertSettingsIntent(ctx: Context): Intent =
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)

    fun openApp(ctx: Context, requestCode: Int, selectKey: String?): PendingIntent {
        val i = Intent(ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (selectKey != null) i.putExtra(EXTRA_SELECT, selectKey)
        return PendingIntent.getActivity(ctx, requestCode, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    fun ongoing(ctx: Context, text: String): Notification {
        val stop = PendingIntent.getService(
            ctx, 1, Intent(ctx, ScanService::class.java).setAction(ScanService.ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val b = Notification.Builder(ctx, CH_SCAN)
            .setSmallIcon(R.drawable.ic_stat_radar)
            .setContentTitle("AirScope is scanning")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setContentIntent(openApp(ctx, 0, null))
            .addAction(Notification.Action.Builder(Icon.createWithResource(ctx, R.drawable.ic_stat_radar), "Stop", stop).build())
        if (Build.VERSION.SDK_INT >= 31) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        return b.build()
    }

    fun updateOngoing(ctx: Context, text: String) {
        if (!canPost(ctx)) return
        try {
            ctx.getSystemService(NotificationManager::class.java).notify(ScanService.NOTIF_ID, ongoing(ctx, text))
        } catch (_: SecurityException) { }
    }

    // Android drops an app's notifications past ~50 active ones, so alerts reuse a small ring of ids
    // (the oldest alert of that kind is replaced) instead of one id per device / camera.
    private val slots = LinkedHashMap<String, Int>()

    private fun slotId(base: Int, size: Int, key: String): Int = synchronized(slots) {
        val k = "$base|$key"
        slots.remove(k)?.let { slots[k] = it; return it } // refresh recency
        val mine = slots.filterKeys { it.startsWith("$base|") }
        val id = (base until base + size).firstOrNull { it !in mine.values } ?: run {
            val oldest = mine.keys.first()
            slots.remove(oldest)!!
        }
        slots[k] = id
        id
    }

    private fun post(
        ctx: Context, channel: String, id: Int, title: String, text: String, intent: PendingIntent,
        timeoutMs: Long = 0L, group: String? = null,
    ) {
        if (!canPost(ctx)) return
        val b = Notification.Builder(ctx, channel)
            .setSmallIcon(R.drawable.ic_stat_radar)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_STATUS)
            .setContentIntent(intent)
        if (timeoutMs > 0) b.setTimeoutAfter(timeoutMs)
        if (group != null) b.setGroup(group)
        val n = b.build()
        try { ctx.getSystemService(NotificationManager::class.java).notify(id, n) } catch (_: SecurityException) { }
    }

    /** Called from the engine thread with a live Device. */
    fun deviceAlert(ctx: Context, d: Device, distText: String) {
        val cls = AlertTones.classify(d)
        val title = when {
            d.category == Category.POLICE -> when {
                d.label.startsWith("Axon") -> "Police equipment nearby (Axon)"
                d.label.startsWith("Flock") -> "Flock Safety device detected"
                d.label.startsWith("Raven") -> "Gunshot detector nearby"
                d.label.startsWith("Police vehicle") -> "Police vehicle nearby (by its network name)"
                d.label.startsWith("Traffic") -> "Traffic / enforcement camera nearby"
                else -> d.label + " nearby"
            }
            d.category == Category.DRONE -> "Drone nearby: ${d.label}"
            d.bleType in Classifier.TRACKERS && cls == AlertClass.FOLLOWING -> "Tracker has moved with you"
            d.bleType in Classifier.TRACKERS -> "Tracker detected nearby"
            else -> "High-risk signal: ${d.displayName()}"
        }
        val text = "${d.displayName()} · ${d.smoothRssi} dBm · $distText\n" + d.flags.joinToString(" · ") +
            "\n\nTap to open and track its signal."
        val id = slotId(1000, 15, d.key)
        val ch = cls.channel
        post(ctx, ch, id, title, text, openApp(ctx, id, d.key), group = "devices")
    }

    /** A security event that isn't about one device (BLE spam flood, Wi-Fi disruption). */
    fun eventAlert(ctx: Context, e: SecurityEvent) {
        val title = when (e.kind) {
            "BLE-SPAM" -> "Bluetooth pairing spam nearby"
            "WIFI-DISRUPT" -> "Wi-Fi disruption (indicator, not proof)"
            else -> "Security event"
        }
        val id = slotId(300_000, 8, e.kind + e.time)
        post(ctx, AlertTones.eventClass(e.kind).channel, id, title, e.text + "\n\nMORE → Security log has the details.", openApp(ctx, id, null), timeoutMs = 30 * 60_000L, group = "security")
    }

    fun alprAlert(ctx: Context, h: AlprHit, course: Double?) {
        val a = h.alpr
        val where = if (course != null && Geo.angleDiff(h.bearing, course) <= 45) "ahead" else Geo.cardinal(h.bearing)
        val title = "${a.title().removeSuffix(" (mapped)")} ${fmtDistUnit(h.dist)} $where"
        val text = listOfNotNull(
            a.operator?.let { "Operator: $it" },
            a.direction?.let { "Camera faces: $it" },
            if (a.type == "ALPR") "Mapped on OpenStreetMap (DeFlock)." else "Mapped on OpenStreetMap.",
        ).joinToString("\n")
        val id = slotId(200_000, 8, "MAP:${a.id}")
        // A passed camera stops mattering after a while: the alert clears itself after 20 minutes.
        post(ctx, AlertClass.CAMERA.channel, id, title, text, openApp(ctx, id, "MAP:${a.id}"), timeoutMs = 20 * 60_000L, group = "alpr")
    }

    /** The scan ended while you were not looking at the app: one silent summary, tap for the full report. */
    fun trip(ctx: Context, r: Trip.Report) {
        val i = Intent(ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(EXTRA_TRIP, true)
        val pi = PendingIntent.getActivity(ctx, TRIP_ID, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        post(ctx, CH_TRIP, TRIP_ID, "Trip report: " + r.headline, r.text, pi, timeoutMs = 12 * 3_600_000L)
    }

    fun update(ctx: Context, title: String, text: String, intent: PendingIntent? = null) {
        post(ctx, CH_UPDATE, UPDATE_ID, title, text, intent ?: openApp(ctx, UPDATE_ID, null))
    }
}
