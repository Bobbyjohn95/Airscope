package com.k.airscope

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.GnssMeasurementRequest
import android.location.GnssMeasurementsEvent
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.SystemClock
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.Executor

/**
 * Position (GNSS -> Kalman filter), the street map around and ahead of you, and mapped ALPRs.
 * - Asks Android for its highest-accuracy, fastest location updates and keeps the GNSS chip in
 *   full-tracking mode (no duty cycling) for better accuracy and responsiveness.
 * - Every radio reading can be tagged with where you were at its exact reception time.
 * - At highway speed it prefetches roads-only map chunks about a minute ahead of you.
 * All state is touched on the engine thread.
 */
class GeoTracker {
    val filter = PositionFilter()

    @Volatile var lat: Double? = null
        private set
    @Volatile var lon: Double? = null
        private set
    @Volatile var accuracy: Double = 0.0
        private set
    @Volatile var vx = 0.0
        private set
    @Volatile var vy = 0.0
        private set
    @Volatile var fixNanos = 0L
        private set
    /** True while lat/lon is only a rough position (network / coarse fused / last known): map and camera data only. */
    @Volatile var rough: Boolean = false
        private set
    /** Position for things that must not be guessed (places, Wi-Fi memory, the security log): null while rough. */
    val placeLat: Double? get() = if (rough) null else lat
    val placeLon: Double? get() = if (rough) null else lon
    var lastRawAt: Long = 0L
        private set
    private var startedAt = 0L
    /** The rough position's own time, reported accuracy and provider (for ageing and expiry on each tick). */
    private var roughNanos = 0L
    private var roughAcc0 = 0.0
    private var roughSource: String? = null
    private var satsUsed: Int? = null
    private var satsSeen: Int? = null
    val speed: Double get() = kotlin.math.hypot(vx, vy)
    val course: Double? get() = if (speed > 1.5) (Math.toDegrees(Math.atan2(vx, vy)) + 360) % 360 else null

    @Volatile var gnss: String = ""
        private set
    /** Mapped-camera data status ("12 mapped within 8 km", "ALPR data unavailable"). */
    @Volatile var status: String = ""
        private set
    /** Position status while there is no precise fix ("waiting for GPS · 3/11 satellites · …", "rough position ±800 m"); empty with a precise fix. */
    @Volatile var posStatus: String = ""
        private set
    @Volatile var mapStatus: String = ""
        private set
    /** Newest first. */
    @Volatile var chunks: List<MapData> = emptyList()
        private set
    val map: MapData? get() = chunks.firstOrNull()
    @Volatile var mapVersion: Long = 0
        private set

    var alprEnabled = true
    private var alprs: List<Alpr> = emptyList()
    private var alprLat: Double? = null
    private var alprLon: Double? = null
    private var alprAt = 0L
    /** Mapped-camera data for some area has been loaded at least once (download or cache); 0 cameras still counts as loaded. */
    val alprLoaded: Boolean get() = alprAt > 0L
    private var alprFetching = false
    private var alprFailAt = 0L
    // ---- statewide data (Georgia): every mapped surveillance node, kept on the phone (Statewide.kt)
    @Volatile var statewide: List<Alpr> = emptyList()
        private set
    @Volatile private var statewideIndex: Statewide.Index = Statewide.Index(emptyList())
    @Volatile var statewideAt = 0L
        private set
    @Volatile var statewideFetching = false
        private set
    private val statewideLock = java.util.concurrent.atomic.AtomicBoolean(false)
    /** "cell 4 of 9 · 812 so far" while downloading; the last error afterwards; empty when idle. */
    @Volatile var statewideProgress: String = ""
        private set
    private var statewideAutoTriedAt = 0L
    private var statewideAutoCheckedAt = 0L
    private var mapFetching = false
    private var mapFailAt = 0L
    private var warn: String? = null
    private val lastAlert = HashMap<Long, Long>()
    private var lm: LocationManager? = null
    private var handler: Handler? = null
    private var app: Context? = null
    private var executor: Executor? = null
    private var lastGpsNanos = 0L

    private val listener = object : LocationListener {
        override fun onLocationChanged(l: Location) = onFix(l)
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }

    private val gnssStatus = object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(s: GnssStatus) {
            var used = 0; var dual = false; var cn0 = 0.0
            val consts = sortedSetOf<String>()
            for (i in 0 until s.satelliteCount) {
                if (!s.usedInFix(i)) continue
                used++
                cn0 += s.getCn0DbHz(i)
                consts += when (s.getConstellationType(i)) {
                    GnssStatus.CONSTELLATION_GPS -> "GPS"; GnssStatus.CONSTELLATION_GALILEO -> "Galileo"
                    GnssStatus.CONSTELLATION_GLONASS -> "GLONASS"; GnssStatus.CONSTELLATION_BEIDOU -> "BeiDou"
                    GnssStatus.CONSTELLATION_QZSS -> "QZSS"; GnssStatus.CONSTELLATION_IRNSS -> "NavIC"; else -> "other"
                }
                if (s.hasCarrierFrequencyHz(i) && s.getCarrierFrequencyHz(i) < 1.3e9f) dual = true
            }
            gnss = "$used/${s.satelliteCount} sats" + (if (dual) " · L1+L5" else "") +
                (if (used > 0) String.format(Locale.US, " · %.0f dB-Hz", cn0 / used) else "") +
                (if (consts.isNotEmpty()) " · " + consts.joinToString("+") else "")
            satsUsed = used; satsSeen = s.satelliteCount
            if (lat == null) refreshWaiting()
        }
    }

    private val measurements = if (Build.VERSION.SDK_INT >= 31) object : GnssMeasurementsEvent.Callback() {} else null

    /** True when we know where you were at time t precisely enough to place devices. */
    fun positionAt(tNanos: Long): PositionFilter.Pos? {
        if (!filter.initialized) return null
        if (SystemClock.elapsedRealtimeNanos() - filter.lastNanos > 6_000_000_000L) return null
        // Heard more than 3 s after the last GPS fix: where you were is a guess (90+ m at highway speed).
        if (tNanos - filter.lastNanos > 3_000_000_000L) return null
        val p = filter.at(tNanos) ?: return null
        return if (p.accM <= 20.0) p else null
    }

    @SuppressLint("MissingPermission")
    fun start(ctx: Context, h: Handler) {
        if (lm != null) return
        app = ctx.applicationContext
        handler = h
        startedAt = System.currentTimeMillis()
        satsUsed = null; satsSeen = null
        val ex = Executor { h.post(it) }
        executor = ex
        if (chunks.isEmpty()) loadMapCache()
        if (alprs.isEmpty()) loadAlprCache()
        if (statewide.isEmpty() && statewideAt == 0L) loadStatewideAsync()
        if (ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            warn = "Location permission needed for GPS and the map"
            return
        }
        val m = ctx.getSystemService(LocationManager::class.java) ?: return
        lm = m
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                val fast = LocationRequest.Builder(500L).setQuality(LocationRequest.QUALITY_HIGH_ACCURACY)
                    .setMinUpdateIntervalMillis(0L).setMinUpdateDistanceMeters(0f).build()
                if (LocationManager.GPS_PROVIDER in m.allProviders) m.requestLocationUpdates(LocationManager.GPS_PROVIDER, fast, ex, listener)
                val coarse = LocationRequest.Builder(2_000L).setQuality(LocationRequest.QUALITY_BALANCED_POWER_ACCURACY).build()
                if (LocationManager.NETWORK_PROVIDER in m.allProviders) m.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, coarse, ex, listener)
                // The platform's fused provider (no Play Services needed): whatever is best right now, also indoors.
                if ("fused" in m.allProviders) m.requestLocationUpdates("fused", coarse, ex, listener)
                // Full tracking: keeps the GNSS chip from duty-cycling (Developer option "Force full GNSS measurements")
                measurements?.let {
                    try { m.registerGnssMeasurementsCallback(GnssMeasurementRequest.Builder().setFullTracking(true).build(), ex, it) } catch (_: Exception) { }
                }
            } else {
                if (LocationManager.GPS_PROVIDER in m.allProviders) m.requestLocationUpdates(LocationManager.GPS_PROVIDER, 500L, 0f, listener, h.looper)
                if (LocationManager.NETWORK_PROVIDER in m.allProviders) m.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 2_000L, 0f, listener, h.looper)
            }
        } catch (_: Exception) { }
        try {
            if (Build.VERSION.SDK_INT >= 30) m.registerGnssStatusCallback(ex, gnssStatus) else m.registerGnssStatusCallback(gnssStatus, h)
        } catch (_: Exception) { }
        // Where you were last: fresh enough = a real fix; up to half an hour old = a rough position to start from.
        val known = ArrayList<Location>()
        for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, "fused")) {
            if (p !in m.allProviders) continue
            try { m.getLastKnownLocation(p)?.let { known += it } } catch (_: Exception) { }
        }
        known.sortedBy { it.elapsedRealtimeNanos }.forEach { onFix(it) } // oldest first: the newest position wins
        if (lat == null) refreshWaiting()
    }

    /** Status while no position has arrived: what is being waited for and what you can do about it. */
    private fun refreshWaiting() {
        val m = lm ?: return
        val net = try { m.isProviderEnabled(LocationManager.NETWORK_PROVIDER) } catch (_: Exception) { false }
        val on = try { m.isLocationEnabled } catch (_: Exception) { true }
        posStatus = FixPolicy.waitingStatus(on, net, satsUsed, satsSeen, (System.currentTimeMillis() - startedAt) / 1000)
        if (status.isEmpty()) status = "waiting for a position"
    }

    /**
     * Engine tick: keep the waiting text current (satellite reports only come while the chip is searching), age a
     * rough position (its circle grows, its text says how old it is) and drop it once it is too old to mean anything.
     */
    fun tick() {
        if (lm == null) return
        if (statewideAt != 0L) maybeAutoFetchStatewide()
        if (rough) {
            val ageS = ((SystemClock.elapsedRealtimeNanos() - roughNanos) / 1_000_000_000L).coerceAtLeast(0L)
            if (FixPolicy.roughExpired(ageS)) clearRough()
            else { accuracy = FixPolicy.agedAccuracy(roughAcc0, ageS); posStatus = FixPolicy.roughStatus(accuracy, roughSource, ageS) }
        }
        if (lat == null) refreshWaiting()
    }

    private fun clearRough() {
        if (!rough) return
        lat = null; lon = null; accuracy = 0.0; rough = false; roughNanos = 0L; roughSource = null; posStatus = ""
    }

    fun stop() {
        val m = lm ?: return
        clearRough() // a rough position must not be shown as current on the next START, hours later
        // nor a precise one: the filter is time-guarded, but lat/lon/speed would be shown as live after STOP
        lat = null; lon = null; accuracy = 0.0; vx = 0.0; vy = 0.0
        posStatus = ""
        try { m.removeUpdates(listener) } catch (_: Exception) { }
        try { m.unregisterGnssStatusCallback(gnssStatus) } catch (_: Exception) { }
        if (Build.VERSION.SDK_INT >= 31) measurements?.let { try { m.unregisterGnssMeasurementsCallback(it) } catch (_: Exception) { } }
        lm = null
    }

    private fun onFix(l: Location) {
        val tN = l.elapsedRealtimeNanos
        val nowN = SystemClock.elapsedRealtimeNanos()
        val ageS = ((nowN - tN) / 1_000_000_000L).coerceAtLeast(0L)
        val sinceGps = if (lastGpsNanos == 0L) null else ((nowN - lastGpsNanos) / 1_000_000_000L).coerceAtLeast(0L)
        val acc = if (l.hasAccuracy()) l.accuracy.toDouble() else null
        when (FixPolicy.use(l.provider, acc, ageS, sinceGps)) {
            FixPolicy.Use.DROP -> return
            FixPolicy.Use.ROUGH -> {
                // Never older than the position already shown (a newer precise fix, or a newer rough one).
                if (tN <= filter.lastNanos || tN <= roughNanos) return
                lat = l.latitude; lon = l.longitude; rough = true
                roughNanos = tN; roughAcc0 = acc!!; roughSource = l.provider
                accuracy = FixPolicy.agedAccuracy(acc, ageS)
                vx = 0.0; vy = 0.0 // no speed or course can be claimed from a rough position
                lastRawAt = System.currentTimeMillis()
                posStatus = FixPolicy.roughStatus(accuracy, l.provider, ageS)
                warn = null
                updateMap()
                if (alprEnabled) maybeFetchAlprs()
                return
            }
            FixPolicy.Use.PRECISE -> {}
        }
        val isGps = l.provider == LocationManager.GPS_PROVIDER || (l.provider == "fused" && acc!! <= FixPolicy.FUSED_PRECISE_M)
        if (isGps) lastGpsNanos = tN
        // Coarse network fixes only fill in when GPS has gone quiet (indoors).
        else if (tN - lastGpsNanos < 10_000_000_000L) return
        if (tN <= filter.lastNanos) return
        filter.update(
            PositionFilter.Fix(
                l.latitude, l.longitude, l.accuracy.toDouble(),
                if (l.hasSpeed()) l.speed.toDouble() else null,
                if (l.hasSpeedAccuracy()) l.speedAccuracyMetersPerSecond.toDouble() else null,
                if (l.hasBearing()) l.bearing.toDouble() else null,
                if (l.hasBearingAccuracy()) l.bearingAccuracyDegrees.toDouble() else null,
                tN,
            ),
        )
        val p = filter.current() ?: return
        lat = p.lat; lon = p.lon; accuracy = p.accM; vx = p.vx; vy = p.vy; fixNanos = filter.lastNanos; rough = false; roughNanos = 0L
        lastRawAt = System.currentTimeMillis()
        posStatus = ""
        warn = null
        updateMap()
        if (alprEnabled) maybeFetchAlprs()
    }

    // ---------------------------------------------------------------- street map (vector tiles)

    @Volatile private var tileMgr: TileManager? = null
    /** Map tiles: downloaded, cached on the phone, shared with the offline-download screen. */
    fun tiles(ctx: Context): TileManager = tileMgr ?: synchronized(this) {
        tileMgr ?: TileManager(java.io.File(ctx.applicationContext.filesDir, "tiles")).also { tm ->
            tm.onLoaded = { handler?.post { refreshTiles() } }
            tileMgr = tm
        }
    }
    /** Fixed drawing origin for the map (moves only after 25 km) so tiles never shift the view. */
    @Volatile var origin: LocalProj? = null
        private set
    /** Predicted road ahead while driving (lat, lon points), for preloading and for drawing. */
    @Volatile var predicted: List<DoubleArray> = emptyList()
        private set
    private var predTiles: List<Tiles.TileId> = emptyList()
    private var lastPredAt = 0L
    private var overpassChunks: List<MapData> = emptyList()
    private var shownKeys = ""

    private fun wantedTiles(la: Double, lo: Double): List<Tiles.TileId> {
        val fast = speed > 12.0
        val around = Tiles.around(la, lo, if (fast) 1200.0 else 1500.0, TileManager.Z)
        return (around + predTiles).distinct()
    }

    /** Engine thread, on each GPS fix: ask for the tiles around you and along the road ahead. */
    private fun updateMap() {
        val la = lat ?: return
        val lo = lon ?: return
        val ctx = app ?: return
        val o = origin
        if (o == null || Geo.distanceM(o.lat0, o.lon0, la, lo) > 25_000) origin = LocalProj(la, lo)
        val now = System.currentTimeMillis()
        val c = course
        if (speed > 6.0 && c != null) {
            if (now - lastPredAt > 3_000) {
                lastPredAt = now
                val pred = RoutePredictor.predict(chunks, la, lo, c, (speed * 120).coerceIn(1500.0, 6000.0))
                predicted = pred.main
                predTiles = RoutePredictor.tiles(pred)
            }
        } else if (predTiles.isNotEmpty() || predicted.isNotEmpty()) { predTiles = emptyList(); predicted = emptyList() }
        tiles(ctx).request(wantedTiles(la, lo))
        refreshTiles()
        // Fallback: tile server unreachable and nothing saved for here -> try the old Overpass street query
        val st = tiles(ctx).stats
        if (chunks.isEmpty() && st.failed >= 3 && now - st.lastOkAt > 60_000) maybeFetchMap()
    }

    /** Engine thread: show the tiles that are ready (nearest first). */
    private fun refreshTiles() {
        val la = lat ?: return
        val lo = lon ?: return
        val tm = tileMgr ?: return
        val ready = wantedTiles(la, lo).mapNotNull { tm.cached(it) }
            .sortedBy { Geo.distanceM(it.lat0, it.lon0, la, lo) }
            .take(24)
        val keys = ready.joinToString(",") { it.key }
        if (ready.isEmpty()) {
            if (chunks.isEmpty() && overpassChunks.isNotEmpty()) { chunks = overpassChunks; mapVersion++ }
            val st = tm.stats
            mapStatus = when {
                st.failed > 0 && st.lastOkAt == 0L -> "map server unreachable (${st.lastError ?: "no answer"})"
                else -> "downloading map tiles…"
            }
            return
        }
        if (keys != shownKeys) {
            shownKeys = keys
            chunks = ready
            mapVersion++
        }
        val st = tm.stats
        val roads = ready.sumOf { m -> m.roads.count { !it.labelOnly } }
        val blds = ready.sumOf { it.buildings.size }
        mapStatus = "${ready.size} tiles · $roads roads · $blds buildings" +
            (if (st.failed > 0 && clockMs() - st.lastErrorAt < 30_000) " · some tiles failing (${st.lastError})" else "") +
            (if (predicted.isNotEmpty()) " · preloading route ahead" else "")
    }

    private fun clockMs() = System.currentTimeMillis()

    /** Old method (Overpass query), kept only as a fallback when the tile server can't be reached. */
    private fun maybeFetchMap() {
        val la = lat ?: return
        val lo = lon ?: return
        val now = System.currentTimeMillis()
        if (mapFetching || now - mapFailAt < 60_000) return
        val fast = speed > 12.0 // ~27 mph+
        // Look ahead along the road at speed
        val lead = if (fast) (speed * 60).coerceAtMost(2500.0) else 0.0
        val c = course
        val tLat: Double; val tLon: Double
        if (c != null && lead > 0) {
            val pr = LocalProj(la, lo)
            tLat = pr.lat(lead * Math.cos(Math.toRadians(c))); tLon = pr.lon(lead * Math.sin(Math.toRadians(c)))
        } else { tLat = la; tLon = lo }
        val covered = chunks.any { ch ->
            // On foot / in town we need buildings around you, which only reach DETAIL_RADIUS from a chunk's center.
            val reach = if (fast) ch.radiusM * 0.55 else minOf(ch.radiusM * 0.55, MapData.DETAIL_RADIUS - 150.0)
            Geo.distanceM(ch.lat0, ch.lon0, tLat, tLon) < reach && (fast || !ch.fast) &&
                now - ch.fetchedAt < 14L * 24 * 3_600_000
        }
        if (covered) return
        val h = handler ?: return
        mapFetching = true
        mapStatus = if (fast) "loading roads ahead…" else "downloading street map…"
        Thread {
            val res = try {
                val json = download(if (fast) MapData.fastQuery(tLat, tLon) else MapData.query(tLat, tLon))
                Result.success(json to MapData.parse(json, tLat, tLon, System.currentTimeMillis(), fast))
            } catch (e: Throwable) { Result.failure(e) } // Throwable: a StackOverflowError from a hostile body must not kill the thread
            h.post {
                mapFetching = false
                res.onSuccess { (json, data) ->
                    overpassChunks = (listOf(data) + overpassChunks).take(4)
                    if (chunks.isEmpty() || chunks.all { it.key.isEmpty() }) { chunks = overpassChunks; mapVersion++ }
                    mapStatus = "${data.roads.size} roads" + if (!data.fast) " · ${data.buildings.size} buildings" else " (highway mode)"
                    if (!data.fast) saveCache("map_cache.txt", tLat, tLon, json)
                }.onFailure {
                    mapFailAt = System.currentTimeMillis()
                    mapStatus = if (chunks.isEmpty()) "no street map (needs internet / Network permission)" else "street map (cached)"
                }
            }
        }.apply { isDaemon = true }.start()
    }

    private fun loadMapCache() {
        readCache("map_cache.txt")?.let { (la, lo, at, json) ->
            try {
                overpassChunks = listOf(MapData.parse(json, la, lo, at))
                chunks = overpassChunks
                mapVersion++
                mapStatus = "street map (cached)"
            } catch (_: Exception) { }
        }
    }

    /** OSM building containing / nearest to a point, with its label. */
    fun buildingAt(la: Double, lo: Double, maxM: Double = 0.0): MapData.Building? {
        for (ch in chunks) {
            if (ch.fast || ch.buildings.isEmpty()) continue
            ch.buildingAt(ch.proj.x(lo), ch.proj.y(la), maxM)?.let { return it }
        }
        return null
    }

    // ---------------------------------------------------------------- mapped ALPRs

    /** Last failure reason written to the session log (retries every 2 min: log a reason once, not every time). */
    private var alprLastLogged: String? = null

    private fun maybeFetchAlprs() {
        val la = lat ?: return
        val lo = lon ?: return
        val now = System.currentTimeMillis()
        val moved = alprLat?.let { Geo.distanceM(it, alprLon!!, la, lo) } ?: Double.MAX_VALUE
        val stale = now - alprAt > 6 * 3_600_000L
        if (alprFetching || now - alprFailAt < 120_000 || (moved < AlprLogic.REFETCH_MOVE_M && !stale)) return
        val h = handler ?: return
        alprFetching = true
        status = "downloading ALPR map data…"
        Thread {
            // Parse off the engine thread, inside the try: a bad body is a failed download, never a crash.
            val res = try {
                val json = download(AlprLogic.overpassQuery(la, lo))
                Result.success(json to AlprLogic.parse(json))
            } catch (e: Throwable) { Result.failure(e) } // Throwable: a StackOverflowError from a hostile body must not kill the thread
            h.post {
                alprFetching = false
                res.onSuccess { (json, parsed) ->
                    alprs = parsed
                    alprLat = la; alprLon = lo; alprAt = System.currentTimeMillis()
                    status = "${alprs.size} mapped within 8 km"
                    saveCache("alpr_cache.txt", la, lo, json)
                    alprLastLogged = null
                    Engine.store.log("SYS", "Mapped ALPR data: ${alprs.size} within 8 km")
                }.onFailure { e ->
                    alprFailAt = System.currentTimeMillis()
                    status = if (alprs.isEmpty()) "ALPR data unavailable" else "${alprs.size} mapped (cached)"
                    val reason = e.message ?: e.javaClass.simpleName
                    // A server that answered, but not with data, is not a connectivity problem: say what came back
                    warn = if (reason.startsWith("not JSON") || reason.startsWith("empty answer") || reason.startsWith("Overpass busy"))
                        "Camera map servers answered without data ($reason); will retry"
                    else "Couldn't download map data (no internet, or GrapheneOS Network permission off)"
                    if (reason != alprLastLogged) { alprLastLogged = reason; Engine.store.log("SYS", "ALPR map download failed: $reason") }
                }
            }
        }.apply { isDaemon = true }.start()
    }

    // ---------------------------------------------------------------- statewide (Georgia)

    private fun loadStatewideAsync() {
        val ctx = app ?: return
        val h = handler ?: return
        Thread {
            val loaded = try { Statewide.deserialize(File(ctx.filesDir, Statewide.FILE).readText()) } catch (_: Exception) { null }
            h.post {
                if (loaded != null && statewide.isEmpty()) { statewide = loaded.list; statewideIndex = Statewide.Index(loaded.list); statewideAt = loaded.fetchedAt }
                else if (loaded == null && statewideAt == 0L) statewideAt = -1L // nothing usable on disk: known, so the auto-download may start
                maybeAutoFetchStatewide()
            }
        }.apply { isDaemon = true }.start()
    }

    /** Download by itself when there is nothing on the phone or it is a week old, and only over an unmetered network. */
    private fun maybeAutoFetchStatewide() {
        val ctx = app ?: return
        val now = System.currentTimeMillis()
        if (now - statewideAutoCheckedAt < 60_000) return // the network check once a minute, not every tick
        statewideAutoCheckedAt = now
        val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java) ?: return
        val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val unmetered = caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
        val validated = caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true &&
            caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        if (!Statewide.shouldAutoFetch(statewideAt != 0L, statewideAt, statewideFetching, statewideAutoTriedAt, now, unmetered, validated)) return
        statewideAutoTriedAt = now
        fetchStatewide("weekly refresh over Wi-Fi")
    }

    /**
     * Downloads the whole state, cell by cell, on a background thread; any thread may call it. Keeps the old data
     * until the new set is complete (a half-downloaded state would be a map with holes that looked finished).
     */
    fun fetchStatewide(reason: String): Boolean {
        val ctx = app ?: return false
        val h = handler ?: return false
        if (!statewideLock.compareAndSet(false, true)) return false
        statewideFetching = true
        statewideProgress = "starting…"
        Thread {
            var error: String? = null
            var list: List<Alpr> = emptyList()
            var now = 0L
            try {
                val cells = Statewide.cells()
                val all = ArrayList<Alpr>()
                for ((i, cell) in cells.withIndex()) {
                    statewideProgress = "cell ${i + 1} of ${cells.size} · ${all.size} so far"
                    var got: List<Alpr>? = null
                    var last: String? = null
                    for (attempt in 1..3) { // a busy server gets a second and third chance before the whole state is given up
                        try { got = Statewide.parse(download(Statewide.query(cell))); break }
                        catch (e: Throwable) { last = e.message ?: e.javaClass.simpleName; if (attempt < 3) Thread.sleep(4_000L * attempt) }
                    }
                    if (got == null) { error = "cell ${i + 1} of ${cells.size}: $last"; break }
                    all += got
                }
                now = System.currentTimeMillis()
                if (error == null) {
                    list = all.distinctBy { it.id }
                    // Written to a temp file and renamed: a kill mid-write can never leave a half state that looks finished
                    val f = File(ctx.filesDir, Statewide.FILE); val tmp = File(ctx.filesDir, Statewide.FILE + ".tmp")
                    tmp.writeText(Statewide.serialize(list, now))
                    if (!tmp.renameTo(f)) { f.delete(); if (!tmp.renameTo(f)) error = "couldn't save the file" }
                }
            } catch (e: Throwable) {
                error = e.message ?: e.javaClass.simpleName
                now = System.currentTimeMillis()
            }
            val err = error
            h.post {
                try {
                    if (err == null) {
                        statewide = list; statewideIndex = Statewide.Index(list); statewideAt = now
                        statewideProgress = ""
                        Engine.store.log("SYS", "Georgia data ($reason): " + Statewide.summary(list, now, now))
                        android.util.Log.i("AirScope", "Georgia data ($reason): " + Statewide.summary(list, now, now))
                    } else {
                        statewideProgress = "failed: $err"
                        Engine.store.log("SYS", "Georgia data download failed ($reason): $err")
                        android.util.Log.w("AirScope", "Georgia data download failed ($reason): $err")
                    }
                } finally {
                    statewideFetching = false
                    statewideLock.set(false)
                    Engine.publish()
                }
            }
        }.apply { isDaemon = true }.start()
        return true
    }

    /** The statewide summary line for the MORE menu / dialog. */
    fun statewideSummary(now: Long = System.currentTimeMillis()): String = when {
        statewideFetching -> "Downloading Georgia data: $statewideProgress"
        statewide.isEmpty() -> "No Georgia data on the phone yet" + (if (statewideProgress.isNotEmpty()) " ($statewideProgress)" else "")
        else -> Statewide.summary(statewide, statewideAt, now) + (if (statewideProgress.startsWith("failed")) " · last refresh $statewideProgress" else "")
    }

    private fun loadAlprCache() {
        readCache("alpr_cache.txt")?.let { (la, lo, at, json) ->
            try {
                alprs = AlprLogic.parse(json)
                alprLat = la; alprLon = lo; alprAt = at
                status = "${alprs.size} mapped (cached)"
            } catch (_: Exception) { }
        }
    }

    /**
     * Mapped nodes near a PRECISE fix (a rough position would put a camera "127 m away" that may be 1 km off): the
     * live 8 km set plus the statewide set. Alerting kinds within 3 km; map-only kinds (CCTV, police stations, ...)
     * within 1 km and at most the 40 nearest, so a downtown of CCTV cannot bury the list.
     */
    fun hits(): List<AlprHit> {
        if (rough) return emptyList()
        val la = lat ?: return emptyList()
        val lo = lon ?: return emptyList()
        val merged = Statewide.merge(alprs, statewideIndex.near(la, lo, 3_000.0))
        val all = AlprLogic.hits(merged, la, lo, 3_000.0)
        val alerting = all.filter { it.alpr.alerts }
        val mapOnly = all.filter { !it.alpr.alerts && it.dist <= 1_000.0 }.take(40)
        return (alerting + mapOnly).sortedBy { it.dist }
    }

    /** Cameras that should alert now (each at most once per 20 minutes). */
    fun dueAlerts(now: Long): List<AlprHit> {
        if (!alprEnabled || now - lastRawAt > 10_000) return emptyList()
        val out = ArrayList<AlprHit>()
        for (h in hits()) {
            if (!h.alpr.alerts) continue
            if (!AlprLogic.shouldAlert(h, speed, course)) continue
            if (now - (lastAlert[h.alpr.id] ?: 0L) < 20 * 60_000L) continue
            lastAlert[h.alpr.id] = now
            out += h
        }
        return out
    }

    fun warning(): String? = warn

    // ---------------------------------------------------------------- network + cache

    private val OVERPASS_ERROR = Regex("\"remark\"\\s*:\\s*\"[^\"]*(error|timed out|timeout|out of memory)", RegexOption.IGNORE_CASE)

    private fun download(query: String): String {
        val endpoints = AlprLogic.OVERPASS_HOSTS.map { "$it/api/interpreter" }
        var last: Exception? = null
        for (ep in endpoints) {
            try {
                val c = URL(ep).openConnection() as HttpURLConnection
                c.requestMethod = "POST"
                c.connectTimeout = 15_000
                c.readTimeout = 60_000
                c.doOutput = true
                c.setRequestProperty("User-Agent", "AirScope/2 (personal passive-RF app)")
                c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                c.outputStream.use { it.write(("data=" + URLEncoder.encode(query, "UTF-8")).toByteArray()) }
                if (c.responseCode != 200) throw IllegalStateException("HTTP ${c.responseCode}")
                val body = c.inputStream.bufferedReader().use { it.readText() }
                // Overpass reports timeouts / overload as HTTP 200 with a "remark" and partial data: not a success.
                if (Statewide.serverRemark(body, OVERPASS_ERROR)) throw IllegalStateException("Overpass busy")
                AlprLogic.notJsonReason(body)?.let { throw IllegalStateException(it) } // try the next server
                return body
            } catch (e: Exception) {
                last = e
            }
        }
        throw last ?: IllegalStateException("no endpoint")
    }

    private fun saveCache(name: String, la: Double, lo: Double, json: String) {
        try { File(app!!.filesDir, name).writeText("$la,$lo,${System.currentTimeMillis()}\n$json") } catch (_: Exception) { }
    }

    private data class Cached(val lat: Double, val lon: Double, val at: Long, val json: String)

    private fun readCache(name: String): Cached? = try {
        val f = File(app!!.filesDir, name)
        if (!f.exists()) null else {
            val text = f.readText()
            val nl = text.indexOf('\n')
            val head = text.substring(0, nl).split(',')
            Cached(head[0].toDouble(), head[1].toDouble(), head[2].toLong(), text.substring(nl + 1))
        }
    } catch (_: Exception) { null }
}
