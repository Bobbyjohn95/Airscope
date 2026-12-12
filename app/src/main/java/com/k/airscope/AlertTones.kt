package com.k.airscope

/**
 * v3.3 alert signatures: every alert belongs to one of four kinds, and each kind has its own notification channel
 * with its own vibration pattern and its own sound, so a buzz in the pocket already says what it is about:
 * three long pulses = something is following you; a fast quadruple = an attack tool or disruption; one firm pulse =
 * a camera, police equipment or a drone; a short double = a tracker nearby or another watched signal.
 * The sound and vibration of every kind are ordinary notification-channel settings, so each can be changed or
 * silenced by hand (MORE -> Alert sounds & vibration). Nothing here decides WHETHER an alert fires (Heuristics does);
 * this only sorts alerts that already fire. Pure Kotlin so the sorting and the patterns are unit-tested.
 */
enum class AlertClass(
    /** Notification channel id. */
    val channel: String,
    /** Channel name as the phone's settings show it. */
    val title: String,
    val description: String,
    /** Android vibration pattern: off/on milliseconds, starting with a delay. */
    val vibration: LongArray,
) {
    FOLLOWING(
        "alerts_following", "Following you",
        "A device or tracker that keeps turning up where you are, or a tracker riding along; three long pulses",
        longArrayOf(0, 450, 220, 450, 220, 450),
    ),
    ATTACK(
        "alerts_attack", "Attack tools & disruption",
        "Wi-Fi/Bluetooth attack tools, a possible evil twin of a network you know, pairing spam, Wi-Fi disruption; a fast quadruple",
        longArrayOf(0, 110, 70, 110, 70, 110, 70, 110),
    ),
    CAMERA(
        "alerts_camera", "Cameras, police & drones",
        "Mapped ALPR cameras, Flock / Axon / gunshot-detector equipment, police vehicles, drones; one firm pulse",
        longArrayOf(0, 320),
    ),
    WATCH(
        "alerts_watch", "Trackers nearby & other alerts",
        "A tracker nearby, a device you asked to watch, anything else scored high-risk; a short double",
        longArrayOf(0, 140, 110, 140),
    );
}

object AlertTones {
    /** Channel group that holds the four kinds, so they sit together on the phone's notification settings page. */
    const val GROUP = "alerts_by_kind"

    /** Channels that existed before v3.3.2 ("alerts", "police"): removed so the settings page shows only the four kinds. */
    val RETIRED_CHANNELS = listOf("alerts", "police")

    /**
     * Which kind a device alert is. Following wins (a camera that follows you is still following you), then attack
     * tools and evil twins, then the camera / police / drone family; everything else (trackers merely nearby, watched
     * devices, new-here, generic high-risk) is a watch alert.
     */
    fun classify(category: Category, bleType: String, level: Level, secTags: Collection<String>): AlertClass = when {
        "following" in secTags -> AlertClass.FOLLOWING
        bleType in Classifier.TRACKERS && level == Level.HIGH -> AlertClass.FOLLOWING // "Tracker may be traveling with you"
        "attack-tool" in secTags || "evil-twin" in secTags -> AlertClass.ATTACK
        category == Category.POLICE || category == Category.DRONE -> AlertClass.CAMERA
        else -> AlertClass.WATCH
    }

    /** Security events that are not about one device: BLE pairing spam and Wi-Fi disruption are attack-class. */
    fun eventClass(kind: String): AlertClass = when (kind) {
        "BLE-SPAM", "WIFI-DISRUPT" -> AlertClass.ATTACK
        else -> AlertClass.WATCH
    }

    /**
     * Which of the phone's own notification sounds (sorted by title, [n] of them) each kind gets, in enum order, spread
     * across the list so the four sound as different as that phone allows. Fewer than four sounds: the phone's
     * default for everyone (null) rather than two kinds sharing a sound by accident.
     */
    fun spread(n: Int): List<Int?> {
        val k = AlertClass.values().size
        if (n < k) return List(k) { null }
        return List(k) { i -> (i * n) / k }
    }
}
