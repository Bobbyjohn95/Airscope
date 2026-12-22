package com.k.airscope

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Process

/**
 * Background engine: owns the device store on its own thread so radio callbacks, classification
 * and scoring never block the UI. The UI and web HUD read immutable [snapshot]s.
 */
object Engine {
    private var thread: HandlerThread? = null
    lateinit var handler: Handler
        private set
    private lateinit var app: Context

    /** Engine-thread only. */
    val store = DeviceStore()
    val db = VendorDb()
    val geo = GeoTracker()
    val history = HistoryDb()
    /** Networks you've spent time near: best security + makers, for evil-twin checks (saved on the phone only). */
    val ssids = SsidMemory()
    /** Marked places (home, work) and what is normally there; security events; disruption and BLE-spam watches. */
    val places = Places()
    val secLog = SecurityLog()
    val disruption = DisruptionWatch()
    val bleSpam = BleSpamWatch()
    private var lastSpamCheck = 0L
    /** Called on the engine thread for a security event that isn't about one device. */
    @Volatile var eventAlert: ((SecurityEvent) -> Unit)? = null
    @Volatile var lanRowsAll: List<LanDirectory.LanRow> = emptyList()
        private set
    /** Immutable copy of the marked places for the UI thread. */
    class PlaceView(val name: String, val lat: Double, val lon: Double, val days: Int, val known: Int, val learned: Boolean)
    @Volatile var placeViews: List<PlaceView> = emptyList()
        private set
    /** Names announced on the Wi-Fi network you're joined to (mDNS / SSDP), receive-only. */
    val lan = LanDirectory()
    private var lanListener: LanListener? = null
    @Volatile var lanOn = true
    private var lastLanMatch = 0L
    private var lastHistorySave = 0L
    private var lastHistoryTouch = 0L

    @Volatile var snapshot: Snapshot = Snapshot.EMPTY
        private set
    @Volatile var snapshotJson: String = "{\"devices\":[],\"timeline\":[]}"
        private set
    private var mapJsonCache: Pair<Long, String>? = null

    /** Street-map geometry for the web HUD (cached per map version). */
    fun mapJson(): String {
        val v = geo.mapVersion
        mapJsonCache?.let { if (it.first == v) return it.second }
        val o = geo.origin
        val json = if (o != null && geo.chunks.isNotEmpty()) Exporter.mapJsonMerged(geo.chunks, geo.lat ?: o.lat0, geo.lon ?: o.lon0) else Exporter.mapJson(geo.map)
        return json.also { mapJsonCache = v to it }
    }
    @Volatile var running = false
        private set
    @Volatile var wifiOn = true
    @Volatile var bleOn = true
    /** One device seen during the current scan session (also ones no longer in range). */
    class SessionRow(
        val key: String, val title: String, val kind: Kind, val category: Category, val vendor: String,
        val sightings: Int, val firstSeen: Long, val lastSeen: Long, val bestRssi: Int, val spreadM: Double, val score: Int,
    )

    /** Everything seen this session, came-back devices first. Refreshed every few seconds. */
    @Volatile var session: List<SessionRow> = emptyList()
    @Volatile var sessionStartedAt = 0L
    private var lastSessionAt = 0L

    // ---- trip report: what this session added up to (engine thread; the UI reads lastTrip)
    /** Report of the last finished scan session (survives until the next one ends). */
    @Volatile var lastTrip: Trip.Report? = null
        private set
    private val odometer = Odometer()
    private val tripPlaceMs = LinkedHashMap<String, Long>()
    private val tripCameras = ArrayList<Trip.Camera>()
    private var lastTickAt = 0L
    private var odoNanos = 0L
    /** For the status line (UI thread reads): the marked place you are at right now, and metres covered this session. */
    @Volatile var hereName: String? = null
        private set
    @Volatile var tripMovedM: Double? = null
        private set

    /** Engine thread: forget this session's trip so far (a fix from before the session must not count as its start). */
    private fun resetTrip() { odometer.reset(); tripPlaceMs.clear(); tripCameras.clear(); lastTickAt = 0L; odoNanos = geo.fixNanos; tripMovedM = null; hereName = null }

    private fun tripInput(now: Long, live: Boolean): Trip.Input {
        val start = store.sessionStart
        val heard = store.devices.values.filter { it.lastSeen >= start && it.readings > 0 }
        val rows = heard.asSequence()
            .map { d ->
                Trip.Row(
                    d.displayName(), d.kind, d.category, d.sightings.coerceAtLeast(1), d.score, d.secTags, d.followM,
                    // history.touch runs once a minute, so a fixed address heard only briefly was never checked (-1)
                    daysSeen = if (!HistoryDb.shouldTrack(d)) 0 else if (d.daysSeen == 0) -1 else d.daysSeen,
                    grade = if (d.kind == Kind.WIFI) WifiSecurity.grade(d.security, d.wps).first else null,
                    placeNote = d.placeNote, bleTracker = d.bleType in Classifier.TRACKERS, spreadM = d.sightSpreadM,
                    yours = d.trusted || d.priority < 0, fixedGear = Heuristics.fixedGear(d),
                )
            }
            .take(2000).toList()
        val places = tripPlaceMs.map { Trip.Stop(it.key, (it.value / 60_000L).toInt()) }.filter { it.minutes >= 1 }
        return Trip.Input(start, now, odometer.distanceOrNull, rows, secLog.snapshot, ArrayList(tripCameras), places, live,
            cameraAlerts = alprOn, cameraMap = geo.alprLoaded, heard = heard.size)
    }

    /** Engine thread: the report for the session so far (while scanning) or the finished one. */
    private fun buildTrip(now: Long, live: Boolean): Trip.Report = Trip.build(tripInput(now, live))

    /** The report of the scan so far, delivered on the engine thread (null when nothing is running). */
    fun tripNow(cb: (Trip.Report?) -> Unit) = post { cb(if (running) buildTrip(System.currentTimeMillis(), live = true) else null) }

    private fun refreshSession(now: Long) {
        if (now - lastSessionAt < 5_000) return
        lastSessionAt = now
        sessionStartedAt = store.sessionStart
        session = store.devices.values.asSequence()
            .filter { it.lastSeen >= store.sessionStart && it.readings > 0 }
            .map { SessionRow(it.key, it.displayName(), it.kind, it.category, it.vendor, it.sightings.coerceAtLeast(1),
                maxOf(it.firstSeen, store.sessionStart), it.lastSeen, it.rssiMax, it.sightSpreadM, it.score) }
            .sortedWith(compareByDescending<SessionRow> { it.sightings }.thenByDescending { it.score }.thenByDescending { it.lastSeen })
            .take(1000)
            .toList()
    }

    /** Distance model in use. With [envAuto] it follows what you're doing; otherwise it's your choice. */
    @Volatile var env = Env.INDOOR
    @Volatile var envAuto = true
    private var drivingUntil = 0L
    private var envCandidate = Env.INDOOR
    private var envCandidateSince = 0L

    /**
     * Engine thread. Driving (over ~16 mph) -> car, and it stays "car" for a minute after you slow down (traffic lights).
     * Otherwise a clear, fresh GPS fix means outdoors; a weak or missing one means indoors. Changes need 20 s to stick.
     */
    private fun updateAutoEnv(now: Long) {
        if (!envAuto) return
        val fresh = android.os.SystemClock.elapsedRealtimeNanos() - geo.fixNanos < 10_000_000_000L && geo.lat != null
        if (fresh && geo.speed > 7.0) drivingUntil = now + 60_000
        val want = when {
            now < drivingUntil -> Env.CAR
            fresh && geo.accuracy <= 8.0 -> Env.OPEN
            else -> Env.INDOOR
        }
        if (want == Env.CAR) { env = Env.CAR; envCandidate = want; return } // switch to car right away
        if (want != envCandidate) { envCandidate = want; envCandidateSince = now }
        if (env != want && now - envCandidateSince >= 20_000) env = want
    }
    @Volatile var alprOn = true
    /** Scan radius (m): devices farther than this are hidden and never alert. 0 = unlimited. Belongs to the current [scanMode]. */
    @Volatile var radiusM = 0

    // ---- v3.3 modes: Walk / Drive / Home, each with its own radius + alert level (see Modes.kt)
    @Volatile var scanMode = ScanMode.WALK
        private set
    @Volatile var modeAuto = true
        private set
    @Volatile var modeSettings: Map<ScanMode, ModeSettings> = Modes.migrate(emptyMap(), null)
        private set
    private val modeLock = Any()
    /** The current mode's own settings (what the R: button and the Alerts line edit). */
    fun currentModeSettings(): ModeSettings = modeSettings[scanMode] ?: Modes.DEFAULT

    private var modeCandidate = ScanMode.WALK
    private var modeCandidateSince = 0L

    /**
     * Any thread: switch to [m] and take over its radius + alert level; one SYS log line per real switch, no
     * notification. The store belongs to the engine thread, so the log line is posted there (quiet = the Prefs load
     * before the engine exists).
     */
    private fun applyMode(m: ScanMode, now: Long, quiet: Boolean = false) = synchronized(modeLock) {
        val s = modeSettings[m] ?: Modes.DEFAULT
        val changed = m != scanMode
        scanMode = m
        modeCandidate = m
        radiusM = s.radiusM
        Heuristics.alertLevel = s.alertLevel
        if (changed && !quiet) {
            val text = Modes.describe(m, s) + if (modeAuto) "" else " (pinned)"
            handler.post { store.log("SYS", text, now) }
        }
    }

    /** Settings loaded from the phone (Prefs): per-mode values, then the pinned mode or auto. */
    fun loadModes(settings: Map<ScanMode, ModeSettings>, pinned: ScanMode?) = synchronized(modeLock) {
        modeSettings = settings
        modeAuto = pinned == null
        applyMode(pinned ?: scanMode, System.currentTimeMillis(), quiet = true)
    }

    /** UI thread: pin a mode, or go back to automatic (the engine re-picks at its next tick). */
    fun setMode(auto: Boolean, m: ScanMode) = synchronized(modeLock) {
        modeAuto = auto
        applyMode(m, System.currentTimeMillis())
        if (auto) autoPickMode(System.currentTimeMillis())
    }

    /** UI thread: the radius for the current mode. */
    fun setRadius(r: Int) = synchronized(modeLock) {
        val s = currentModeSettings().copy(radiusM = r).normalized()
        modeSettings = modeSettings + (scanMode to s)
        radiusM = s.radiusM
    }

    /** UI thread: the alert level for the current mode. */
    fun setAlertLevel(l: Int) = synchronized(modeLock) {
        val s = currentModeSettings().copy(alertLevel = l).normalized()
        modeSettings = modeSettings + (scanMode to s)
        Heuristics.alertLevel = s.alertLevel
    }

    /**
     * Engine thread (or setMode): follow the car / marked-place state when the mode is not pinned. Drive switches at
     * once (the car model itself is held for a minute), Home/Walk only after the new pick has held for 20 s, so a rough
     * fix at the edge of a marked place cannot flap the radius and alerts every tick.
     */
    private fun autoPickMode(now: Long) = synchronized(modeLock) {
        if (modeAuto) {
            val want = Modes.pick(env, hereName != null)
            if (want != modeCandidate) { modeCandidate = want; modeCandidateSince = now }
            if (want != scanMode && (want == ScanMode.DRIVE || now - modeCandidateSince >= MODE_SETTLE_MS)) applyMode(want, now)
        }
    }
    const val MODE_SETTLE_MS = 20_000L
    val RADIUS_STEPS = intArrayOf(0, 25, 50, 100, 250, 500, 1000)
    fun radiusLabel(): String = if (radiusM == 0) "R:ALL" else if (radiusM >= 1000) "R:${radiusM / 1000}km" else "R:${radiusM}m"
    @Volatile var hudOn = false
    /** Phone heading (true north) and its accuracy, set by the screen while it's open; shared with the HUD. */
    @Volatile var heading: Double? = null
    @Volatile var headingAcc: Double = 45.0
    @Volatile var hudToken = ""
    @Volatile var dbStatus = "built-in tables"

    /** Called on the engine thread when a device should raise a notification. */
    @Volatile var deviceAlert: ((Device) -> Unit)? = null
    @Volatile var alprAlert: ((AlprHit) -> Unit)? = null

    private var scanner: SignalScanner? = null
    private var version = 0L

    fun init(ctx: Context) {
        if (thread != null) return
        app = ctx.applicationContext
        Prefs.load(app)
        val t = HandlerThread("airscope-engine", Process.THREAD_PRIORITY_DEFAULT)
        t.start()
        thread = t
        handler = Handler(t.looper)
        Exporter.elapsedNanos = { android.os.SystemClock.elapsedRealtimeNanos() }
        Exporter.heading = { heading?.let { it to headingAcc } }
        handler.post {
            loadDb()
            publish()
        }
    }

    fun post(r: () -> Unit) {
        handler.post(r)
    }

    private fun loadDb() {
        fun lines(name: String): Sequence<String>? = try {
            app.assets.open("db/$name").bufferedReader().readLines().asSequence()
        } catch (_: Exception) {
            null
        }
        lines("oui.tsv")?.let { db.loadOui(it) }
        lines("ble_companies.tsv")?.let { db.loadCompanies(it) }
        lines("ble_uuids.tsv")?.let { db.loadUuids(it) }
        dbStatus = if (db.ouiCount > 0) "${db.ouiCount} MAC vendors · ${db.companyCount} BLE companies" else "built-in tables (full vendor DB not bundled)"
        try {
            val f = java.io.File(app.filesDir, "history.tsv")
            if (f.exists()) history.load(f.readLines().asSequence())
        } catch (_: Exception) { }
        try {
            val f = java.io.File(app.filesDir, "ssids.tsv")
            if (f.exists()) ssids.load(f.readText())
        } catch (_: Exception) { }
        try {
            val f = java.io.File(app.filesDir, "places.tsv")
            if (f.exists()) places.load(f.readText())
        } catch (_: Exception) { }
        Heuristics.ssidMemory = ssids
    }

    private fun saveHistory() {
        if (history.dirty) try { java.io.File(app.filesDir, "history.tsv").writeText(history.dump()); history.dirty = false } catch (_: Exception) { }
        if (ssids.dirty) try { java.io.File(app.filesDir, "ssids.tsv").writeText(ssids.dump()); ssids.dirty = false } catch (_: Exception) { }
        if (places.dirty) try { java.io.File(app.filesDir, "places.tsv").writeText(places.dump()); places.dirty = false } catch (_: Exception) { }
    }

    /** Engine thread. */
    fun startScanning() {
        if (running) return
        running = true
        store.sessionStart = System.currentTimeMillis()
        store.log("SYS", "New scan session")
        resetTrip()
        scanner = SignalScanner(app, handler).also { it.start() }
        syncLan()
        geo.alprEnabled = alprOn
        geo.start(app, handler)
        handler.removeCallbacks(tick)
        handler.post(tick)
    }

    /** Engine thread. */
    fun stopScanning() {
        if (!running) return
        running = false
        handler.removeCallbacks(tick)
        scanner?.stop()
        scanner = null
        lanListener?.stop(); lanListener = null
        geo.stop()
        saveHistory()
        val now = System.currentTimeMillis()
        val trip = tripInput(now, live = false)
        if (Trip.worthIt(trip)) { lastTrip = Trip.build(trip); store.log("SYS", "Trip report: " + lastTrip!!.headline, now) }
        publish()
    }

    /** Engine thread: the LAN listener runs only while scanning and while it's switched on. */
    private fun syncLan() {
        val want = running && lanOn
        if (want && lanListener == null) lanListener = LanListener(app, handler, lan).also { it.start() }
        if (!want && lanListener != null) { lanListener?.stop(); lanListener = null }
    }

    /** Engine thread: the phone's own Wi-Fi connection went away (disruption watch). */
    fun onWifiLost() { if (running) scanner?.onWifiLost() }

    fun setLan(on: Boolean) = post {
        lanOn = on
        syncLan()
        Prefs.save(app)
        publish()
    }

    /** Copies for the UI thread (engine-built; the directory itself is engine-only). */
    @Volatile var lanRows: List<LanDirectory.LanRow> = emptyList()
        private set
    @Volatile var lanStatusText: String = "off"
        private set
    private var lastLanRows = 0L

    private fun publishLan(now: Long) {
        if (now - lastLanRows < 2_000 && lanRows.isNotEmpty() == lan.entries.isNotEmpty()) return
        lastLanRows = now
        lanRows = if (lanOn) lan.rows(now) else emptyList()
        lanRowsAll = if (lanOn) lan.rowsAll(now) else emptyList()
        publishPlaces()
        lanStatusText = if (!lanOn) "off" else lan.status + (lanListener?.error?.let { " · $it" } ?: "") + " · ${lan.entries.size} known · ${lanListener?.packets ?: 0} packets"
    }

    /** Engine thread: a BLE device whose broadcast name also shows up as a hostname on your Wi-Fi gets that link. */
    private fun matchLanNames(now: Long) {
        if (now - lastLanMatch < 10_000) return
        lastLanMatch = now
        for (d in store.active(now)) {
            if (d.name.isBlank()) continue
            val e = if (lan.entries.isEmpty()) null else lan.matching(d.name, now)
            if (e == null) { d.lanNote = ""; continue }
            d.lanNote = (e.host.ifBlank { e.title() }) + " (" + e.ip + ")" + (if (e.model.isNotBlank()) " · " + e.model else "")
            if (d.owner.isBlank() && e.owner.isNotBlank()) { d.owner = e.owner; d.ownerFromLan = true }
        }
    }

    private val eventNotified = HashMap<String, Pair<Long, Int>>() // kind -> (last notified, how many times)

    /**
     * Engine thread: record a security event and log it. The notification respects the alert level ("critical only"
     * = log only) and backs off per kind (10 min, then 1 h, then 6 h) so a flaky router can't nag all day.
     */
    fun securityEvent(kind: String, text: String, now: Long = System.currentTimeMillis()) {
        val e = secLog.add(kind, text, now, geo.placeLat, geo.placeLon)
        store.log("SEC", text, now)
        if (Heuristics.alertLevel < 1) return
        val (lastAt, times) = eventNotified[kind] ?: (0L to 0)
        val gap = when (times) { 0 -> 0L; 1 -> 10 * 60_000L; 2 -> 60 * 60_000L; else -> 6 * 60 * 60_000L }
        if (now - lastAt < gap) return
        eventNotified[kind] = now to times + 1
        eventAlert?.invoke(e)
    }

    /** Null on success, else why not (no fix / fix too rough to mark a 150 m place). */
    fun addPlace(name: String): String? {
        val la = geo.placeLat; val lo = geo.placeLon
        if (la == null || lo == null) return if (geo.rough) "Only a rough position right now: a place needs a real GPS fix" else "No GPS fix yet: try again in a moment"
        if (geo.accuracy > 50) return "GPS fix is ±${geo.accuracy.toInt()} m right now: step outside or wait for a sharper fix"
        post { places.add(name, la, lo); saveHistory(); publishPlaces(); publish() }
        return null
    }

    private fun publishPlaces() { placeViews = places.places.map { PlaceView(it.name, it.lat, it.lon, it.days, it.known.size, it.learned) } }

    fun removePlace(name: String) = post { places.remove(name); saveHistory(); publishPlaces(); publish() }

    fun clearSecurityLog() = post { secLog.clear(); publish() }

    fun setAlpr(on: Boolean) = post {
        alprOn = on
        geo.alprEnabled = on
        Prefs.save(app)
    }

    fun setTrusted(key: String, on: Boolean) = post {
        store.setTrusted(key, on)
        Prefs.saveTrusted(app, store.trustedKeys)
        publish()
    }

    fun clear() = post {
        store.clear()
        resetTrip()
        publish()
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            val now = System.currentTimeMillis()
            scanner?.syncBle()
            updateAutoEnv(now)
            geo.tick()
            Heuristics.myLat = geo.placeLat; Heuristics.myLon = geo.placeLon
            refreshSession(now)
            store.linkRotated(now) // same device under a new random address: keep its history in one place
            val here = places.at(geo.placeLat, geo.placeLon)
            hereName = here?.name
            autoPickMode(now)
            for (d in places.learn(here, store.active(now), now)) store.log("PLACE", "${d.displayName()} [${d.id}]: ${d.placeNote}", now)
            if (here != null && lastTickAt > 0) tripPlaceMs[here.name] = (tripPlaceMs[here.name] ?: 0L) + (now - lastTickAt).coerceIn(0L, 5_000L)
            lastTickAt = now
            geo.placeLat?.let { la -> geo.placeLon?.let { lo -> if (geo.fixNanos != odoNanos) { odoNanos = geo.fixNanos; odometer.add(la, lo, geo.accuracy) } } }
            tripMovedM = odometer.distanceOrNull
            if (now - lastSpamCheck > 3_000) { lastSpamCheck = now; bleSpam.check(now) { store.devices[it] }?.let { securityEvent("BLE-SPAM", it, now) } }
            if (store.choicesChanged) { store.choicesChanged = false; Prefs.savePriorities(app, store.priorities); Prefs.saveTrusted(app, store.trustedKeys) }
            matchLanNames(now)
            for (d in store.rescore(now) { withinRadius(it, now) && it.priority >= 0 }) deviceAlert?.invoke(d)
            // Re-estimate map positions for devices with new GPS-tagged samples: least recently estimated
            // first, so a newly appeared device is never starved by busy older ones.
            store.devices.values.asSequence()
                .filter { it.track.dirty && store.isActive(it, now) }
                .sortedBy { it.track.estAt }
                .take(20)
                .toList()
                .forEach { locate(it, now) }
            if (now - lastHistoryTouch > 60_000) {
                lastHistoryTouch = now
                for (d in store.active(now)) {
                    if (HistoryDb.shouldTrack(d)) {
                        val r = history.touch(d.key, now)
                        d.firstEver = r.first; d.daysSeen = r.days
                    }
                    if (d.kind == Kind.WIFI && d.name.isNotBlank()) ssids.touch(d.name, d.security, d.id, ((now - d.presentSince) / 60_000).toInt(), geo.placeLat, geo.placeLon, now)
                }
                ssids.expire(now)
            }
            if (now - lastHistorySave > 5 * 60_000) { lastHistorySave = now; saveHistory() }
            if (alprOn) for (h in geo.dueAlerts(now)) {
                alprAlert?.invoke(h)
                if (tripCameras.size < 200) tripCameras += Trip.Camera(h.alpr.title().removeSuffix(" (mapped)"), now, h.dist)
            }
            publish()
            handler.postDelayed(this, 500)
        }
    }

    private val MOBILE = setOf(Category.PHONE, Category.WEARABLE, Category.TRACKER, Category.VEHICLE)
    private val FIXED = setOf(Category.NETWORK, Category.CAMERA_IOT)

    /** Engine thread: estimate where a device is, using the street map to settle ambiguous cases. */
    private fun locate(d: Device, now: Long) {
        val tr = d.track
        if (d.followM > 300) { // it's moving with you: there is no fixed spot to find
            tr.dirty = false; tr.located = false; tr.ambiguous = false; tr.estAt = now
            return
        }
        val (prior, sigma) = Distance.locatorPrior(d)
        // Long holds only for gear that stays put: Wi-Fi networks/IoT and recognised IoT gadgets. An unknown BLE
        // device is filed under NETWORK too, but is as likely a phone in a pocket, so it gets the short hold.
        val staysPut = d.category in FIXED && (d.kind == Kind.WIFI || d.category == Category.CAMERA_IOT)
        Locator.estimate(tr, prior, sigma, env, now, if (d.category in MOBILE) 120_000L else null, longHold = staysPut)
        d.sideFromMap = false
        // Two equally good spots? Wi-Fi gear and IoT devices sit inside buildings: pick the side with one.
        // (Compare the fresh fit, not the spot being held on the map from an earlier good fix.)
        if (tr.ambiguous && d.category in FIXED && tr.altLat != null) {
            val a = geo.buildingAt(tr.fitLat, tr.fitLon, 4.0)
            val b = geo.buildingAt(tr.altLat!!, tr.altLon!!, 4.0)
            if ((a != null) != (b != null)) {
                var la = tr.fitLat; var lo = tr.fitLon
                if (b != null) { la = tr.altLat!!; lo = tr.altLon!!; tr.altLat = tr.fitLat; tr.altLon = tr.fitLon }
                val good = tr.rawErrM <= 45
                tr.ambiguous = !good
                tr.estLat = la; tr.estLon = lo // the side with the building is the first candidate shown
                Locator.settlePublic(tr, good, la, lo, tr.rawErrM, now)
                d.sideFromMap = tr.located
            }
        }
        d.building = if (tr.located && d.category in FIXED + Category.POLICE) {
            geo.buildingAt(tr.estLat, tr.estLon, minOf(tr.errM, 15.0))?.let { it.label ?: "a building" }
        } else null
    }

    /**
     * Engine thread: tag a reading with where you were at its exact reception time (Wi-Fi results
     * can arrive seconds after the beacon was heard: ~90 m at highway speed), and track whether the
     * device is traveling with you.
     */
    fun recordObservation(d: Device, rssi: Int, now: Long, rxNanos: Long) {
        val pos = geo.positionAt(rxNanos) ?: return
        // Remember where each sighting began
        if (d.sightPlaces.size < d.sightings.coerceAtMost(10)) {
            for (p in d.sightPlaces) d.sightSpreadM = maxOf(d.sightSpreadM, Geo.distanceM(p[0], p[1], pos.lat, pos.lon))
            d.sightPlaces += doubleArrayOf(pos.lat, pos.lon)
        }
        Locator.add(d.track, pos.lat, pos.lon, rssi.toDouble(), now, pos.accM, env)
        // Following: how far you really traveled while it stayed close and in continuous view.
        // Counted from an anchor point in 10 m+ steps, so GPS jitter while standing still adds nothing.
        val gap = if (d.lastObsNanos > 0) rxNanos - d.lastObsNanos else -1L
        when {
            d.lastObsNanos == 0L || gap > 45_000_000_000L -> {
                if (gap > 45_000_000_000L) d.followM = 0.0
                d.lastObsLat = pos.lat; d.lastObsLon = pos.lon
            }
            gap > 0 && d.smoothRssi > -85 -> {
                val moved = Geo.distanceM(d.lastObsLat, d.lastObsLon, pos.lat, pos.lon)
                if (moved >= 10.0 + pos.accM) { d.followM += moved; d.lastObsLat = pos.lat; d.lastObsLon = pos.lon }
            }
            gap > 0 -> { d.lastObsLat = pos.lat; d.lastObsLon = pos.lon } // weak: not "with you" right now
        }
        if (rxNanos > d.lastObsNanos) d.lastObsNanos = rxNanos
    }

    /** Engine thread: a measured Wi-Fi RTT distance. */
    fun recordRange(d: Device, meters: Double, std: Double, now: Long, rxNanos: Long) {
        val pos = geo.positionAt(rxNanos) ?: return
        Locator.addRtt(d.track, pos.lat, pos.lon, meters, std, now, pos.accM)
    }

    /**
     * Engine thread: inside the chosen scan radius? Uses the map fix when there is one, else the estimated
     * distance (its optimistic end, so a noisy estimate doesn't push a device out). Hysteresis: a device has to be
     * clearly outside (1.25x) to leave and clearly inside (0.9x) to come back, so nothing flickers at the edge.
     */
    private fun withinRadius(d: Device, now: Long): Boolean {
        val r = radiusM
        if (r == 0) { d.inRadius = true; return true }
        val la = geo.placeLat; val lo = geo.placeLon
        val dist = when {
            d.track.located && la != null && lo != null -> Geo.distanceM(la, lo, d.track.estLat, d.track.estLon)
            d.selfLat != null && d.selfLon != null && la != null && lo != null -> Geo.distanceM(la, lo, d.selfLat!!, d.selfLon!!)
            else -> Distance.estimate(d, env, now).let { (it.meters + it.lo) / 2 }
        }
        d.inRadius = RadiusGate.next(d.inRadius, dist, r.toDouble())
        return d.inRadius
    }

    fun setWatchRules(rules: List<String>) = post {
        store.watchRules = rules
        Prefs.saveWatchRules(app, rules)
        publish()
    }

    fun setPriority(key: String, p: Int) = post {
        store.devices[key]?.let { it.priority = p; it.alerted = false; it.maxLevelLogged = 0 }
        if (p == 0) store.priorities.remove(key) else store.priorities[key] = p
        Prefs.savePriorities(app, store.priorities)
        publish()
    }

    /** Builds the immutable snapshot (engine thread). */
    fun publish() {
        val now = System.currentTimeMillis()
        val lat = geo.lat
        val lon = geo.lon
        val views = ArrayList<DeviceView>()
        val active = store.active(now)
        val ssidCount = HashMap<String, Int>()
        for (d in active) if (d.kind == Kind.WIFI && d.name.isNotBlank()) ssidCount[d.name] = (ssidCount[d.name] ?: 0) + 1
        // Your position predicted to "now" so the list/HUD match the map
        val me = geo.filter.at(android.os.SystemClock.elapsedRealtimeNanos())
        for (d in active) {
            if ((d.kind == Kind.WIFI && !wifiOn) || (d.kind == Kind.BLE && !bleOn)) continue
            // Outside the radius: still listed (dimmed, at the bottom) so tracking never breaks, just no alerts
            withinRadius(d, now)
            views += Snapshot.view(d, env, now, me?.lat ?: geo.placeLat, me?.lon ?: geo.placeLon, if (d.kind == Kind.WIFI) ssidCount[d.name] ?: 0 else 0)
        }
        if (alprOn && lat != null && lon != null) for (h in geo.hits()) if (radiusM == 0 || h.dist <= radiusM) views += Snapshot.alprView(h, now)
        views.sortWith(compareByDescending<DeviceView> { it.priority }.thenByDescending { it.inRadius }.thenByDescending { it.score }.thenBy { it.dist })
        val warning = if (running) scanner?.warning() ?: geo.warning() else null
        val s = Snapshot(
            now, running, warning, views, ArrayList(store.timeline.take(200)), env, geo.status, geo.mapStatus, ++version,
            lat, lon, geo.accuracy, geo.course, geo.mapVersion, geo.vx, geo.vy, geo.fixNanos, geo.gnss, geo.rough, geo.posStatus,
        )
        snapshot = s
        publishLan(now)
        if (hudOn) snapshotJson = Exporter.snapshotJson(s, StatusLine.fromSnapshot(s, hereName, tripMovedM, envAuto && s.hasFix), scanMode.label, modeAuto)
    }
}
