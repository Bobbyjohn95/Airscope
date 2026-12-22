package com.k.airscope

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.bluetooth.BluetoothManager
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.MediaStore
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.text.InputType
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {
    companion object {
        private const val REQ_PERMS = 42
        private const val REQ_START = 43
    }

    private val ui = Handler(Looper.getMainLooper())
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    private lateinit var radar: MapView3D
    private lateinit var btnCompass: TextView
    private lateinit var status: TextView
    private lateinit var voice: TextView
    /** Plain words under the list when it is empty: what the app is doing and when something will show up. */
    private lateinit var emptyLine: TextView
    private lateinit var btnRadius: Button
    private var searchChip: TextView? = null
    /** Current search text (lowercase); empty = everything. */
    private var searchQuery = ""

    private fun matchesQuery(d: DeviceView, q: String): Boolean = DeviceFilter.matchesView(d, q)

    /** Search box: filters list and map live; "Watch" saves the term as a rule that alerts on any match. */
    private fun showSearch() {
        val input = EditText(this).apply {
            setText(searchQuery); hint = "name, maker, MAC, owner:sarah, cat:tracker"; setHintTextColor(Color.GRAY)
            textSize = 14f; typeface = Typeface.MONOSPACE; isSingleLine = true; setSelection(text.length)
        }
        val rules = Engine.store.watchRules
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(8), dp(18), 0); addView(input) }
        box.addView(text(if (rules.isEmpty()) "No watch rules yet. Type a term and tap WATCH: anything matching it is marked ★, listed first and alerts when it appears."
            else "Watch rules (★ + alert on match): " + rules.joinToString(" · ") + "\nTap a rule in MORE → Watch rules to remove it.", 11.5f, Color.LTGRAY).apply { setPadding(0, dp(8), 0, 0) })
        val d = AlertDialog.Builder(this).setTitle("Search devices").setView(box)
            .setPositiveButton("Search", null).setNeutralButton("Watch", null).setNegativeButton("Clear", null).create()
        d.setOnShowListener {
            d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { applySearch(input.text.toString()); d.dismiss() }
            d.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener { applySearch(""); d.dismiss() }
            d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                val t = input.text.toString().trim().lowercase(Locale.US)
                if (t.isEmpty()) { toast("Type something to watch first") } else {
                    Engine.setWatchRules((Engine.store.watchRules + t).distinct()); applySearch(t); toast("Watching \"$t\": matches are starred and alert"); d.dismiss()
                }
            }
        }
        d.show()
        input.requestFocus()
    }

    private fun applySearch(q: String) {
        searchQuery = q.trim().lowercase(Locale.US)
        searchChip?.text = if (searchQuery.isEmpty()) "🔍" else "🔍 $searchQuery ✕"
        searchChip?.let { styleChip(it, searchQuery.isNotEmpty()) }
        lastListVersion = -1
    }

    private fun showWatchRules() {
        val rules = Engine.store.watchRules
        if (rules.isEmpty()) { toast("No watch rules. Use 🔍 → type a term → WATCH"); return }
        AlertDialog.Builder(this).setTitle("Watch rules (tap to remove)")
            .setItems(rules.toTypedArray()) { _, i -> Engine.setWatchRules(rules.filterIndexed { k, _ -> k != i }); toast("Removed \"${rules[i]}\"") }
            .setNegativeButton("Close", null).show()
    }
    private lateinit var trackBar: TextView
    private lateinit var btnScan: Button
    private lateinit var btnView: Button
    private lateinit var btnEnv: Button
    private lateinit var btnLog: Button
    private lateinit var btnWifi: Button
    private lateinit var btnBle: Button
    private lateinit var btnHud: Button
    private lateinit var list: ListView
    private val chips = HashMap<Mode, TextView>()
    private val adapter = RowAdapter()

    private var mode = Mode.ALL
    private var showTimeline = false
    private var selectedKey: String? = null
    private var lastListVersion = -1L
    private var lastListAt = 0L
    private var pendingStart = false
    /** The last trip report this screen has shown (or found on open): a new one appearing while the app is up opens the card. */
    private var shownTrip: Trip.Report? = Engine.lastTrip
    private var hudUrl: String? = null
    private var hudUrlAt = 0L

    // Which way you're facing (true north, with accuracy)
    private lateinit var headingTracker: HeadingTracker
    private var lastCalToast = 0L

    private val ticker = object : Runnable {
        override fun run() {
            refresh()
            ui.postDelayed(this, 250)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Engine.init(this)
        Notifier.ensureChannels(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        mode = runCatching { Mode.valueOf(Prefs.getString(this, "mode", Mode.ALL.name)) }.getOrDefault(Mode.ALL)
        setContentView(buildUi())
        // Not when opened from an alert notification: what you tapped for must not hide behind a poster.
        if (savedInstanceState == null && intent?.getStringExtra(Notifier.EXTRA_SELECT) == null && intent?.getBooleanExtra(Notifier.EXTRA_TRIP, false) != true) showIntro()
        radar.viewMode = runCatching { MapView3D.ViewMode.valueOf(Prefs.getString(this, "view_mode", "CITY")) }.getOrDefault(MapView3D.ViewMode.CITY)
        radar.onViewChanged = { Prefs.putString(this, "view_mode", radar.viewMode.name) }
        radar.predictedRoute = { Engine.geo.predicted }
        radar.onStatusTap = { showDiagnostics() }
        handleIntent(intent)
        headingTracker = HeadingTracker(this)
        radar.headingSource = headingTracker
        Updater.schedule(this)
        if (System.currentTimeMillis() - Prefs.getLong(this, Updater.PREF_LAST) > 3 * 3_600_000L) {
            Updater.checkAsync(this, manual = false)
        }
        // Scanning was on when the app last stopped (e.g. it was updated or Android closed it): pick it back up.
        if (Prefs.getBool(this, "was_running", false) && !Engine.running && granted(Manifest.permission.ACCESS_FINE_LOCATION)) {
            ScanService.start(this)
            toast("Scanning resumed")
        }
        if (!Prefs.getBool(this, "setup_seen", false)) {
            Prefs.putBool(this, "setup_seen", true)
            ui.post { showSetup(firstRun = true) }
        }
    }

    /** The loading screen (K, 2026-12-22): an overlay for ~2 s or until tapped; the app works underneath. */
    private fun showIntro() {
        lateinit var intro: IntroView
        intro = IntroView(this) { ui.post { (intro.parent as? ViewGroup)?.removeView(intro) } }
        addContentView(intro, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(i: Intent?) {
        i?.getStringExtra(Notifier.EXTRA_SELECT)?.let {
            selectedKey = it
            showTimeline = false
        }
        if (i?.getBooleanExtra(Notifier.EXTRA_TRIP, false) == true) {
            i.removeExtra(Notifier.EXTRA_TRIP)
            val r = Engine.lastTrip
            if (r != null) ui.post { showTrip(r) } else toast("That trip report is gone (the app was restarted); the next STOP makes a new one")
        }
    }

    override fun onStart() {
        super.onStart()
        Updater.uiVisible = true
    }

    override fun onStop() {
        super.onStop()
        Updater.uiVisible = false
        // A downloaded update installs now that you've left the app (if you're not scanning).
        if (!Engine.running) Updater.installPendingAsync(this)
    }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        ui.post(ticker)
        headingTracker.start()
        Updater.onReady = { b -> runOnUiThread { showUpdateReady(b) } }
        Updater.pendingBuild(this).takeIf { it > 0 }?.let { showUpdateReady(it) }
    }

    override fun onPause() {
        super.onPause()
        Updater.onReady = null // never keep a gone activity alive from a static field
        ui.removeCallbacks(ticker) // scanning continues in ScanService
        headingTracker.stop()
        Engine.heading = null
    }

    /** A verified update waits: the app asks to be closed and reopened (K's rule), and does it on the button. */
    private var updateDialogBuild = 0
    private fun showUpdateReady(build: Int) {
        if (isFinishing || isDestroyed || build <= 0 || updateDialogBuild == build) return
        updateDialogBuild = build
        val scanning = Engine.running
        if (!packageManager.canRequestPackageInstalls()) {
            // Not a dead end: the one thing in the way is a system switch, so offer it (and let this notice be dismissed).
            AlertDialog.Builder(this)
                .setTitle("New update: restart AirScope")
                .setMessage("AirScope build $build is downloaded and checked, but Android does not let AirScope install its own updates yet. " +
                    "Turn on \"Allow from this source\" for AirScope, then come back.")
                .setPositiveButton("ALLOW INSTALLS") { _, _ -> updateDialogBuild = 0; startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))) }
                .setNegativeButton("LATER") { _, _ -> updateDialogBuild = 0 }
                .show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("New update: restart AirScope")
            .setMessage(Updater.readyText(build, scanning) + "\n\nAirScope closes when you tap the button; open it again afterwards" +
                (if (scanning) " and scanning picks up by itself." else ".") + " If Android asks you to confirm the install, a notification takes you there.")
            .setCancelable(false)
            .setPositiveButton("CLOSE & INSTALL") { _, _ -> closeAndInstall(build, scanning) }
            .show()
    }

    private fun closeAndInstall(build: Int, scanning: Boolean) {
        // Everything that can refuse is checked BEFORE the scan is stopped, so a refused install never leaves you unscanned.
        Updater.installProblem(this)?.let { updateDialogBuild = 0; toast("Update: $it"); return }
        if (scanning) ScanService.stop(this)
        toast("Installing build $build: AirScope will close")
        Thread {
            if (scanning) { var n = 0; while (Engine.running && n++ < 60) Thread.sleep(100) }
            if (Engine.running) { runOnUiThread { updateDialogBuild = 0; toast("The scan did not stop; update not installed. Try again.") }; return@Thread }
            if (scanning) {
                Engine.lastTrip?.let { Notifier.trip(this, it) } // the process is about to be killed: the report lives on as a notification
                Thread.sleep(300)
                Prefs.putBoolNow(this, "was_running", true) // the stop cleared it; written synchronously so the updated app resumes
            }
            val problem = Updater.installPendingNow(this)
            runOnUiThread {
                if (problem != null) {
                    updateDialogBuild = 0; toast("Update: $problem")
                    if (scanning && granted(Manifest.permission.ACCESS_FINE_LOCATION)) ScanService.start(this)
                } else finishAndRemoveTask()
            }
        }.apply { isDaemon = true }.start()
    }

    // ---------- permissions / setup ----------

    private fun runtimePermissions(): List<String> {
        val p = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 31) p += Manifest.permission.BLUETOOTH_SCAN
        if (Build.VERSION.SDK_INT >= 33) {
            p += Manifest.permission.NEARBY_WIFI_DEVICES
            p += Manifest.permission.POST_NOTIFICATIONS
        }
        return p
    }

    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    private fun missingRuntime() = runtimePermissions().filterNot { granted(it) }

    private fun requestRuntime(): Boolean {
        val m = missingRuntime()
        if (m.isEmpty()) return true
        requestPermissions(m.toTypedArray(), REQ_PERMS)
        return false
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_PERMS && requestCode != REQ_START) return
        if (!granted(Manifest.permission.ACCESS_FINE_LOCATION)) {
            toast("Location permission is required: Android only gives Wi-Fi/BLE scan results to apps with it.")
        }
        if (pendingStart && granted(Manifest.permission.ACCESS_FINE_LOCATION)) {
            pendingStart = false
            ScanService.start(this)
        }
        if (requestCode == REQ_PERMS) ui.postDelayed({ showSetup(firstRun = false) }, 300)
    }

    private data class Check(val title: String, val ok: Boolean, val why: String, val fix: (() -> Unit)?)

    private fun checks(): List<Check> {
        val pm = getSystemService(PowerManager::class.java)
        val lm = getSystemService(LocationManager::class.java)
        val bt = getSystemService(BluetoothManager::class.java)?.adapter
        val list = ArrayList<Check>()
        list += Check(
            "Location, Nearby devices & Notifications", missingRuntime().isEmpty(),
            "Needed to see Wi-Fi/BLE results, measure distance and send alerts.",
        ) { requestRuntime() }
        list += Check("Location turned on", lm?.isLocationEnabled == true, "Android hides scan results while Location is off.") {
            startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
        }
        list += Check("Bluetooth turned on", bt?.isEnabled == true, "Needed for trackers, Axon, Flock BLE and drones.") {
            startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
        }
        list += Check(
            "Battery: unrestricted", pm.isIgnoringBatteryOptimizations(packageName),
            "Keeps scanning reliable with the screen off.",
        ) { requestBatteryExemption() }
        list += Check(
            "Network access", granted(Manifest.permission.INTERNET),
            "Only for mapped ALPRs, app updates and the iPhone HUD (GrapheneOS: Network permission).",
        ) { openAppSettings() }
        list += Check(
            "Allowed to install its own updates", packageManager.canRequestPackageInstalls(),
            "Lets AirScope update itself from your GitHub releases.",
        ) {
            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
        }
        list += Check(
            "Optional: names on your Wi-Fi", Engine.lanOn,
            "Receives the Bonjour/UPnP names devices announce on the Wi-Fi you're joined to (\"Johns-MacBook\", \"Living Room TV\"). " +
                "Receive-only, no new prompt: Android's multicast permission is granted at install. Costs some battery while scanning on Wi-Fi; " +
                "MORE → On your Wi-Fi turns it off.",
        ) { Engine.setLan(true) }
        list += Check(
            "Optional: Wi-Fi scan throttling off", false,
            "Developer options → Networking → Wi-Fi scan throttling → off. Otherwise Wi-Fi updates ~every 30 s.",
        ) {
            try { startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) } catch (_: Exception) {
                toast("Turn on Developer options first: Settings → About phone → tap Build number 7 times")
            }
        }
        list += Check(
            "Optional: sharper GPS",
            false,
            "AirScope already asks for full-rate dual-band GPS (L1+L5). For the best fix keep the phone where it sees the sky " +
                "(dash or window), and if your build has it, Developer options → \"Force full GNSS measurements\" → on.",
        ) {
            try { startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) } catch (_: Exception) {
                toast("Turn on Developer options first: Settings → About phone → tap Build number 7 times")
            }
        }
        list += Check(
            "Compass calibrated",
            !headingTracker.needsCalibration && !headingTracker.interference,
            if (headingTracker.interference) "Strong magnetic interference right now (car, steel, magnet case). Move away from metal, then wave the phone in a figure-8."
            else "Wave the phone in a slow figure-8 a few times if the facing cone looks wide or wrong.",
        ) { toast("Wave the phone in a slow figure-8, rotating it on all axes, for ~10 s") }
        return list
    }

    private fun showSetup(firstRun: Boolean) {
        if (isFinishing || isDestroyed) return
        val items = checks()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(8), dp(18), dp(4)) }
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (firstRun) "Set up AirScope" else "Setup check")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Done", null)
            .create()
        if (firstRun) dialog.setOnDismissListener { if (!Prefs.getBool(this, "tour_seen", false)) { Prefs.putBool(this, "tour_seen", true); ui.post { showGuide() } } }
        if (firstRun) box.addView(text("Tap each item that isn't ✓ yet. AirScope only listens: it never connects to or transmits to other devices.\n", 12.5f, Color.LTGRAY))
        for (c in items) {
            val mark = if (c.ok) "✓" else if (c.title.startsWith("Optional")) "○" else "✗"
            val color = if (c.ok) Ui.GREEN else if (c.title.startsWith("Optional")) Ui.DIM else Ui.AMBER
            box.addView(text("$mark  ${c.title}", 14f, color, bold = true))
            box.addView(text(c.why, 12f, Color.LTGRAY).apply { setPadding(dp(22), 0, 0, dp(2)) })
            if (!c.ok && c.fix != null) {
                box.addView(button("FIX") { dialog.dismiss(); c.fix.invoke() }.apply {
                    layoutParams = LinearLayout.LayoutParams(dp(90), ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(22); bottomMargin = dp(8) }
                })
            }
        }
        dialog.show()
    }

    private fun requestBatteryExemption() {
        val pm = getSystemService(PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            toast("Battery is already unrestricted.")
            return
        }
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    private fun openAppSettings() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
    }

    // ---------- actions ----------

    private fun toggleScan() {
        if (Engine.running) {
            ScanService.stop(this)
        } else if (granted(Manifest.permission.ACCESS_FINE_LOCATION)) {
            ScanService.start(this)
            // Nice-to-have permissions (Nearby devices, notifications): ask once, never block scanning.
            val optional = missingRuntime()
            if (optional.isNotEmpty() && !Prefs.getBool(this, "asked_optional", false)) {
                Prefs.putBool(this, "asked_optional", true)
                requestPermissions(optional.toTypedArray(), REQ_START)
            }
            val pm = getSystemService(PowerManager::class.java)
            if (!pm.isIgnoringBatteryOptimizations(packageName) && !Prefs.getBool(this, "asked_battery", false)) {
                Prefs.putBool(this, "asked_battery", true)
                requestBatteryExemption()
            }
        } else {
            pendingStart = true
            requestPermissions(missingRuntime().toTypedArray(), REQ_START)
        }
    }

    private fun toggleHud() {
        Engine.hudOn = !Engine.hudOn
        if (Engine.hudOn && !Engine.running) toast("HUD will start with the scan")
        ScanService.refreshHud(this)
        if (Engine.hudOn) showHudInfo()
    }

    private fun showHudInfo() {
        val urls = ScanService.hudUrls()
        val msg = if (urls.isEmpty()) {
            "Connect this phone to Wi-Fi (or turn on its hotspot and join it from the iPhone), then tap HUD again."
        } else {
            "On your iPhone (same Wi-Fi), open this in Safari:\n\n${urls.joinToString("\n")}\n\n" +
                "Then Share → Add to Home Screen. The key in the link keeps others on the network out.\n\n" +
                "GrapheneOS: the Network permission must be on for the HUD."
        }
        AlertDialog.Builder(this).setTitle("Web HUD for iPhone").setMessage(msg).setPositiveButton("OK", null).show()
    }

    /** Scan radius: ALL -> 25 m -> 50 -> 100 -> 250 -> 500 -> 1 km -> ALL. Long-press the button for a picker. */
    private fun cycleRadius() {
        val steps = Engine.RADIUS_STEPS
        val i = steps.indexOf(Engine.radiusM).let { if (it < 0) 0 else it }
        Engine.setRadius(steps[(i + 1) % steps.size])
        Prefs.save(this)
        radar.zoomToRadius(Engine.radiusM)
        val who = "${Engine.scanMode.label} mode"
        toast(if (Engine.radiusM == 0) "Scan radius for $who: everything in range" else "Scan radius for $who: only devices within ${fmtDistUnit(Engine.radiusM.toDouble())} (others hidden, no alerts)")
        lastListVersion = -1
    }

    private fun pickRadius() {
        val input = EditText(this).apply { hint = "meters (0 = everything)"; inputType = InputType.TYPE_CLASS_NUMBER; setText(if (Engine.radiusM == 0) "" else Engine.radiusM.toString()) }
        AlertDialog.Builder(this).setTitle("Scan radius for ${Engine.scanMode.label} mode").setView(LinearLayout(this).apply { setPadding(dp(18), 0, dp(18), 0); addView(input) })
            .setPositiveButton("Set") { _, _ ->
                Engine.setRadius((input.text.toString().toIntOrNull() ?: 0).coerceIn(0, 5000))
                Prefs.save(this); radar.zoomToRadius(Engine.radiusM); lastListVersion = -1
            }.setNegativeButton("Cancel", null).show()
    }

    private fun cycleAlerts() {
        Engine.setAlertLevel((Heuristics.alertLevel + 1) % 3)
        Prefs.save(this)
        val who = "in ${Engine.scanMode.label} mode"
        toast(when (Heuristics.alertLevel) {
            0 -> "Alerts $who: police, trackers, drones and watched devices only"
            1 -> "Alerts $who: normal (HIGH risk + the above)"
            else -> "Alerts $who: everything MEDIUM and up (chatty)"
        })
    }

    /** MORE -> Mode: auto -> Walk -> Drive -> Home -> auto. Pinning a mode keeps its radius + alerts until you let go. */
    private fun cycleScanMode() {
        val (auto, m) = Modes.next(Engine.modeAuto, Engine.scanMode)
        Engine.setMode(auto, m)
        Prefs.save(this)
        radar.zoomToRadius(Engine.radiusM)
        lastListVersion = -1
        toast(if (Engine.modeAuto) "Mode: automatic (Drive in a car, Home at a marked place, else Walk)" else Modes.describe(Engine.scanMode, Engine.currentModeSettings()) + " (pinned)")
    }

    /** AUTO -> OPEN -> INDOOR -> DENSE -> CAR -> AUTO */
    private fun cycleEnv() {
        val all = Env.values()
        if (Engine.envAuto) {
            Engine.envAuto = false
            Engine.env = all[0]
        } else if (Engine.env.ordinal == all.size - 1) {
            Engine.envAuto = true
        } else {
            Engine.env = all[Engine.env.ordinal + 1]
        }
        Prefs.save(this)
        toast(if (Engine.envAuto) "Distance model: automatic (car when driving, outdoor/indoor from GPS)" else "Distance model: ${Engine.env.label}")
    }

    private fun setMode(m: Mode) {
        mode = m
        Prefs.putString(this, "mode", m.name)
        radar.mode = m
        for ((k, v) in chips) styleChip(v, k == m)
        lastListVersion = -1
    }

    private fun showMore(anchor: View) {
        val pm = PopupMenu(this, anchor)
        pm.menu.add(0, 1, 0, "Setup & permissions")
        pm.menu.add(0, 2, 0, "Updates…")
        pm.menu.add(0, 3, 0, if (Engine.alprOn) "Mapped ALPR alerts: ON" else "Mapped ALPR alerts: OFF")
        pm.menu.add(0, 4, 0, "Export CSV")
        pm.menu.add(0, 5, 0, "Clear session")
        pm.menu.add(0, 7, 0, "Session log (seen again)")
        pm.menu.add(0, 16, 0, if (Engine.running) "Trip report so far…" else "Last trip report…")
        pm.menu.add(0, 13, 0, "On your Wi-Fi (${Engine.lanRows.size} named)…")
        pm.menu.add(0, 14, 0, "Security log (${Engine.secLog.snapshot.size}) & report…")
        pm.menu.add(0, 15, 0, "Places: home / work (${Engine.placeViews.size})…")
        pm.menu.add(0, 11, 0, "Watch rules…")
        pm.menu.add(0, 17, 0, Modes.menuLine(Engine.scanMode, Engine.modeAuto, Engine.currentModeSettings()))
        pm.menu.add(0, 12, 0, "Alerts in ${Engine.scanMode.label} mode: " + Modes.ALERT_WORDS[Heuristics.alertLevel] + " (tap to change)")
        pm.menu.add(0, 18, 0, "Alert sounds & vibration…")
        pm.menu.add(0, 8, 0, "Diagnostics")
        pm.menu.add(0, 9, 0, "Offline map for this area…")
        pm.menu.add(0, 19, 0, "Georgia cameras & police (" + (if (Engine.geo.statewideFetching) "downloading…" else if (Engine.geo.statewide.isEmpty()) "none yet" else String.format(Locale.US, "%,d", Engine.geo.statewide.size)) + ")…")
        pm.menu.add(0, 20, 0, "What am I looking at? (guide)")
        pm.menu.add(0, 6, 0, "About & limits")
        pm.menu.add(0, 10, 0, "Exit (stop everything)")
        pm.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> showSetup(false)
                2 -> showUpdates()
                3 -> { val on = !Engine.alprOn; Engine.setAlpr(on); toast(if (on) "Mapped ALPR alerts on" else "Mapped ALPR alerts off") }
                4 -> export()
                5 -> { Engine.clear(); selectedKey = null }
                6 -> showAbout()
                7 -> showSession()
                8 -> showDiagnostics()
                9 -> showOfflineMap()
                10 -> exitApp()
                11 -> showWatchRules()
                12 -> cycleAlerts()
                13 -> showLan()
                14 -> showSecurityLog()
                15 -> showPlaces()
                19 -> showStatewide()
                20 -> showGuide()
                17 -> cycleScanMode()
                18 -> runCatching { startActivity(Notifier.alertSettingsIntent(this)) }
                    .onFailure { toast("Open the phone's Settings → Apps → AirScope → Notifications to set a sound per alert kind") }
                16 -> if (Engine.running) Engine.tripNow { r -> ui.post { (r ?: Engine.lastTrip)?.let { if (!isDestroyed) showTrip(it) } } }
                      else Engine.lastTrip?.let { showTrip(it) } ?: toast("No trip yet: a report is made when a scan ends (STOP)")
            }
            true
        }
        pm.show()
    }

    /** Security events (BLE spam, Wi-Fi disruption) plus the report export. */
    private fun showSecurityLog() {
        val events = Engine.secLog.snapshot
        val tf = SimpleDateFormat("HH:mm:ss", Locale.US)
        val s = Engine.snapshot
        val flagged = s.devices.count { it.secTags.isNotEmpty() }
        val sb = StringBuilder()
        sb.append("Events this session: ${events.size} · devices with security findings right now: $flagged (SECURITY chip).\n")
        sb.append("A phone can't see raw Wi-Fi frames, so disruption events are indicators, never proof.\n\n")
        if (events.isEmpty()) sb.append("No events. BLE pairing-spam floods and Wi-Fi disruption (all networks vanishing, your connection dropping repeatedly while still) show up here.\n")
        for (e in events.take(100)) sb.append(tf.format(Date(e.time))).append("  ").append(e.kind).append('\n').append("    ").append(e.text).append('\n')
        val tv = text(sb.toString(), 11.5f, Color.LTGRAY).apply { setPadding(dp(16), dp(8), dp(16), dp(8)); setTextIsSelectable(true) }
        AlertDialog.Builder(this).setTitle("Security log")
            .setView(ScrollView(this).apply { addView(tv) })
            .setPositiveButton("Close", null)
            .setNeutralButton("Save report") { _, _ -> exportSecurityReport() }
            .setNegativeButton("Clear") { _, _ -> Engine.clearSecurityLog() }
            .show()
    }

    private fun exportSecurityReport() {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val s = Engine.snapshot
        try {
            saveToDownloads("airscope_security_$stamp.txt", Exporter.securityReport(System.currentTimeMillis(), Engine.secLog.snapshot, s.devices, Engine.sessionStartedAt,
                if (s.hasFix && s.myLon != null) s.myLat!! to s.myLon else null), "text/plain")
            toast("Saved airscope_security_$stamp.txt to Downloads/AirScope")
        } catch (e: Exception) {
            toast("Export failed: ${e.message}")
        }
    }

    /** What the scan session added up to, in plain words: shown when STOP is pressed here, or from MORE at any time. */
    private fun showTrip(r: Trip.Report) {
        if (isFinishing || isDestroyed) return
        if (!r.live) { shownTrip = r; runCatching { getSystemService(NotificationManager::class.java).cancel(Notifier.TRIP_ID) } }
        val tv = text(r.text, 11.5f, Color.LTGRAY).apply { setPadding(dp(16), dp(8), dp(16), dp(8)); setTextIsSelectable(true) }
        AlertDialog.Builder(this).setTitle(if (r.live) "Trip so far" else "Trip report")
            .setView(ScrollView(this).apply { addView(tv) })
            .setPositiveButton("Close", null)
            .setNeutralButton("Share") { _, _ ->
                val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_SUBJECT, "AirScope trip report").putExtra(Intent.EXTRA_TEXT, r.text)
                try { startActivity(Intent.createChooser(send, "Share trip report")) } catch (e: Exception) { toast("Nothing to share with: ${e.message}") }
            }
            .setNegativeButton("Save") { _, _ ->
                val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date(r.start))
                try { saveToDownloads("airscope_trip_$stamp.txt", r.text, "text/plain"); toast("Saved airscope_trip_$stamp.txt to Downloads/AirScope") }
                catch (e: Exception) { toast("Save failed: ${e.message}") }
            }
            .show()
    }

    /** Marked places (home, work): what is normally there is learned over 3 days; new fixed gear then alerts. */
    private fun showPlaces() {
        val list = Engine.placeViews
        val s = Engine.snapshot
        val sb = StringBuilder()
        sb.append("Mark where you are as a place. After 30+ minutes there on 3 different days AirScope knows what's normally there, " +
            "and fixed gear with a fixed address (a camera, hub, router or sensor) that was never seen there before gets a \"new here\" alert. " +
            "Phones, wearables, cars and anything with a random address are never part of this: it is about gear, not people.\n\n")
        if (list.isEmpty()) sb.append("No places yet.\n")
        for (p in list) {
            val here = s.hasFix && s.myLon != null && Geo.distanceM(s.myLat!!, s.myLon, p.lat, p.lon) <= Places.RADIUS_M
            sb.append("• ").append(p.name).append(if (here) "  (you're here)" else "").append('\n')
            sb.append("    ").append(if (p.learned) "learned" else "learning: day ${p.days} of ${Places.LEARN_DAYS}").append(" · ${p.known} devices known\n")
        }
        val tv = text(sb.toString(), 11.5f, Color.LTGRAY).apply { setPadding(dp(16), dp(8), dp(16), dp(8)) }
        val b = AlertDialog.Builder(this).setTitle("Places (${list.size})")
            .setView(ScrollView(this).apply { addView(tv) })
            .setPositiveButton("Close", null)
            .setNeutralButton("Add this place…") { _, _ ->
                val input = EditText(this).apply { hint = "name (Home, Work, Mom's)"; setText(if (list.none { it.name == "Home" }) "Home" else "") }
                AlertDialog.Builder(this).setTitle("Mark this place").setView(input)
                    .setPositiveButton("Save") { _, _ ->
                        val n = input.text.toString().trim()
                        if (n.isEmpty()) toast("Give the place a name") else Engine.addPlace(n).let { err -> toast(err ?: "Saved $n (150 m around here)") }
                    }.setNegativeButton("Cancel", null).show()
            }
        if (list.isNotEmpty()) b.setNegativeButton("Remove…") { _, _ ->
            AlertDialog.Builder(this).setTitle("Remove which place?").setItems(list.map { it.name }.toTypedArray()) { _, i -> Engine.removePlace(list[i].name); toast("Removed ${list[i].name}") }.show()
        }
        b.show()
    }

    /** Devices announcing themselves (Bonjour / UPnP) on the Wi-Fi network the phone is joined to. */
    private fun showLan() {
        val active = Engine.lanRows
        val rows = Engine.lanRowsAll
        val tf = SimpleDateFormat("HH:mm", Locale.US)
        val sb = StringBuilder()
        sb.append(if (Engine.lanOn) "Listening: ${Engine.lanStatusText}\n" else "OFF (tap the button below to turn it on)\n")
        if (rows.size > active.size) sb.append("${active.size} heard in the last 10 min, ${rows.size - active.size} earlier this session.\n")
        sb.append("These are names devices on your current Wi-Fi network announce themselves (Bonjour / UPnP). " +
            "AirScope only receives them; it never asks or connects. Nothing shows on mobile data or on a network that blocks multicast.\n\n")
        if (rows.isEmpty()) sb.append(if (Engine.lanOn) "Nothing heard yet. Announcements are occasional: give it a few minutes on a home Wi-Fi.\n" else "")
        for (e in rows.take(200)) {
            sb.append("• ").append(e.title.take(40))
            if (e.owner.isNotBlank()) sb.append("  👤 ").append(e.owner)
            sb.append('\n')
            val what = e.what
            sb.append("    ").append(e.ip)
            if (e.host.isNotBlank() && e.host != e.title) sb.append(" · ").append(e.host.take(32))
            if (what.isNotBlank()) sb.append("\n    ").append(what.take(90))
            sb.append("\n    heard ").append(tf.format(Date(e.firstSeen))).append("–").append(tf.format(Date(e.lastSeen))).append('\n')
        }
        val tv = text(sb.toString(), 11.5f, Color.LTGRAY).apply { setPadding(dp(16), dp(8), dp(16), dp(8)); setTextIsSelectable(true) }
        AlertDialog.Builder(this).setTitle("On your Wi-Fi (${active.size})")
            .setView(ScrollView(this).apply { addView(tv) })
            .setPositiveButton("Close", null)
            .setNeutralButton(if (Engine.lanOn) "Turn off" else "Turn on") { _, _ -> val on = !Engine.lanOn; Engine.setLan(on); toast(if (on) "Wi-Fi names on (while scanning)" else "Wi-Fi names off") }
            .show()
    }

    /** Every device seen since START, ones that came back (↻) first. */
    private fun showSession() {
        val rows = Engine.session
        val tf = SimpleDateFormat("HH:mm", Locale.US)
        val again = rows.count { it.sightings >= 2 }
        val sb = StringBuilder()
        if (Engine.sessionStartedAt == 0L) sb.append("No scan session yet: tap START.\n")
        else sb.append("Session since ${tf.format(Date(Engine.sessionStartedAt))} · ${rows.size} devices · $again came back (↻)\n")
        sb.append("↻N = seen N separate times (gone 3+ min in between).\n\n")
        for (r in rows.take(300)) {
            val mark = if (r.sightings >= 2) "↻${r.sightings} " else "   "
            sb.append(mark).append(r.title.take(30)).append('\n')
            sb.append("    ").append(r.category.short).append(" · ").append(tf.format(Date(r.firstSeen))).append("–")
                .append(tf.format(Date(r.lastSeen))).append(" · best ").append(r.bestRssi).append(" dBm")
            if (r.spreadM >= 300) sb.append(" · ").append(fmtDistUnit(r.spreadM)).append(" apart")
            if (r.score > 0) sb.append(" · [").append(r.score).append("]")
            sb.append('\n')
        }
        val tv = text(sb.toString(), 11.5f, Color.LTGRAY).apply { setPadding(dp(16), dp(8), dp(16), dp(8)); setTextIsSelectable(true) }
        AlertDialog.Builder(this).setTitle("Session log")
            .setView(ScrollView(this).apply { addView(tv) })
            .setPositiveButton("Close", null)
            .setNeutralButton("Export CSV") { _, _ -> export() }
            .show()
    }

    /** Everything that can go wrong, in plain words, plus a live network test and a copyable report. */
    private fun showDiagnostics() {
        if (isFinishing || isDestroyed) return
        val tv = text(diagnosticsReport(), 11.5f, Color.LTGRAY).apply { setPadding(dp(16), dp(8), dp(16), dp(8)); setTextIsSelectable(true) }
        val d = AlertDialog.Builder(this).setTitle("Diagnostics")
            .setView(ScrollView(this).apply { addView(tv) })
            .setPositiveButton("Test network", null)
            .setNeutralButton("Copy report", null)
            .setNegativeButton("Close", null)
            .create()
        d.setOnShowListener {
            val testBtn = d.getButton(AlertDialog.BUTTON_POSITIVE)
            testBtn.setOnClickListener {
                testBtn.isEnabled = false
                tv.text = diagnosticsReport() + "\n\n== Network test ==\nTesting…"
                Thread {
                    val res = networkTest()
                    ui.post { if (!isDestroyed) { tv.text = diagnosticsReport() + "\n\n== Network test ==\n" + res; testBtn.isEnabled = true } }
                }.apply { isDaemon = true }.start()
            }
            d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                getSystemService(android.content.ClipboardManager::class.java)
                    ?.setPrimaryClip(android.content.ClipData.newPlainText("AirScope diagnostics", tv.text))
                toast("Diagnostics copied: paste it into a message")
            }
        }
        d.show()
    }

    private fun yesNo(b: Boolean) = if (b) "yes" else "NO"

    private fun diagnosticsReport(): String = buildString {
        val s = Engine.snapshot
        val now = System.currentTimeMillis()
        fun ago(t: Long) = if (t <= 0L) "never" else "${(now - t) / 1000} s ago"
        append("AirScope build ").append(runCatching { Updater.installedBuild(this@MainActivity) }.getOrDefault(0L))
            .append(" · scanning: ").append(yesNo(s.scanning)).append('\n')
        s.warning?.let { append("⚠ ").append(it).append('\n') }

        append("\n== Permissions ==\n")
        append("Precise location: ").append(yesNo(granted(Manifest.permission.ACCESS_FINE_LOCATION))).append('\n')
        if (Build.VERSION.SDK_INT >= 31) append("Nearby devices (Bluetooth): ").append(yesNo(granted(Manifest.permission.BLUETOOTH_SCAN))).append('\n')
        if (Build.VERSION.SDK_INT >= 33) {
            append("Nearby Wi-Fi: ").append(yesNo(granted(Manifest.permission.NEARBY_WIFI_DEVICES))).append('\n')
            append("Notifications: ").append(yesNo(granted(Manifest.permission.POST_NOTIFICATIONS))).append('\n')
        }
        append("Battery unrestricted: ").append(yesNo(getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName))).append('\n')

        append("\n== GPS ==\n")
        append("Location on: ").append(yesNo(getSystemService(LocationManager::class.java)?.isLocationEnabled == true)).append('\n')
        val lmNet = try { getSystemService(LocationManager::class.java)?.isProviderEnabled(LocationManager.NETWORK_PROVIDER) == true } catch (_: Exception) { false }
        append("Network location: ").append(if (lmNet) "yes" else "no (GrapheneOS: off unless turned on in Settings → Location; without it nothing arrives indoors)").append('\n')
        if (s.myRough) append("Position: rough only, ").append(s.posStatus.ifEmpty { "±" + fmtDistUnit(s.myAccM) }).append(" (map and camera data only; nothing is placed or measured from it)\n")
        else if (s.myLat == null && s.posStatus.isNotEmpty()) append("Position: ").append(s.posStatus).append('\n')
        if (s.hasFix) {
            append("Fix: ±").append(fmt1(s.myAccM)).append(" m · ").append(s.gnss.ifEmpty { "satellites unknown" }).append('\n')
            append("Speed: ").append((kotlin.math.hypot(s.myVx, s.myVy) * 2.23694).toInt()).append(" mph · distance model: ")
                .append(if (Engine.envAuto) "auto (" + Engine.env.label + ")" else Engine.env.label).append('\n')
        } else append("No fix yet: go outside or near a window. Indoors GPS can take minutes.\n")

        append("\n== Internet ==\n")
        val cm = getSystemService(android.net.ConnectivityManager::class.java)
        val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        if (caps == null) append("No network connection at all.\n") else {
            val kind = when {
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
                else -> "other"
            }
            append("Connected via ").append(kind)
                .append(" · internet verified: ").append(yesNo(caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED))).append('\n')
            val ds = cm.restrictBackgroundStatus
            if (ds == android.net.ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED) {
                append("⚠ Data Saver is ON and limits AirScope on cellular in the background: Settings → Network → Data Saver → allow AirScope.\n")
            }
        }
        append("GrapheneOS: the per-app \"Network\" permission must be on (App info → Permissions).\n")
        append("Names on your Wi-Fi (mDNS/SSDP, receive-only): ").append(Engine.lanStatusText).append('\n')

        append("\n== Mapped cameras & police ==\n")
        append("Around you (8 km, live): ").append(s.alprStatus.ifEmpty { "not started (tap START)" }).append('\n')
        append("Georgia data: ").append(Engine.geo.statewideSummary()).append('\n')

        append("\n== Street map ==\n")
        append("Status: ").append(s.mapStatus.ifEmpty { "not started (tap START)" }).append('\n')
        val tm = Engine.geo.tiles(this@MainActivity)
        val st = tm.stats
        append("Source: OpenFreeMap vector tiles (fast, cached on the phone)\n")
        append("Downloaded ").append(st.downloaded).append(" · from phone storage ").append(st.fromDisk)
            .append(" · failed ").append(st.failed).append(" · last download ").append(st.lastLatencyMs).append(" ms\n")
        append("Last success: ").append(ago(st.lastOkAt)).append('\n')
        st.lastError?.let { append("Last error: ").append(it).append(" (").append(ago(st.lastErrorAt)).append(")\n") }
        val (n, bytes) = tm.diskUsage()
        append("Saved on phone: ").append(n).append(" tiles, ").append(bytes / (1024 * 1024)).append(" MB (works offline)\n")
        if (Engine.geo.predicted.isNotEmpty()) append("Route prediction: preloading ").append(Engine.geo.predicted.size).append(" points ahead\n")
        val fr = radar.streetReused + radar.streetDirect + radar.streetRendered
        if (fr > 0) append("Drawing: ").append(radar.streetReused * 100 / fr).append("% of ").append(fr)
            .append(" frames reused the drawn street layer (").append(radar.streetDirect).append(" drawn while moving, ")
            .append(radar.streetRendered).append(" recordings, last ").append(radar.streetLastRenderMs).append(" ms)\n")
        if (radar.streetDirect > 0 && radar.streetReused > 0) append("Street layer on the UI thread: ")
            .append(fmt1(radar.streetDirectUs / 1000.0 / radar.streetDirect)).append(" ms per frame drawn vs ")
            .append(fmt1(radar.streetReusedUs / 1000.0 / radar.streetReused)).append(" ms per frame reused\n")

        append("\n== Mapped ALPR cameras ==\n").append(s.alprStatus.ifEmpty { if (Engine.alprOn) "not loaded yet" else "off" }).append('\n')

        append("\n== Radios ==\n")
        val bt = getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter
        append("Bluetooth on: ").append(yesNo(bt?.isEnabled == true)).append(" · BLE devices now: ").append(s.devices.count { it.kind == Kind.BLE }).append('\n')
        append("Wi-Fi networks now: ").append(s.devices.count { it.kind == Kind.WIFI }).append('\n')

        append("\n== Compass ==\n").append(headingTracker.diagnostics()).append('\n')

        append("\n== Web HUD ==\n").append(if (Engine.hudOn) "on · " + (ScanService.hudUrls().firstOrNull() ?: "no Wi-Fi address") else "off").append('\n')
        append("\n== Updates ==\n").append(Prefs.getString(this@MainActivity, Updater.PREF_RESULT, "never checked")).append('\n')

        val recent = s.timeline.filter { it.tag == "SYS" && now - it.time < 3_600_000 }.take(8)
        if (recent.isNotEmpty()) {
            append("\n== Recent events ==\n")
            for (e in recent) append(timeFmt.format(Date(e.time))).append("  ").append(e.text).append('\n')
        }
    }

    /** Background thread: can AirScope reach the map tiles, the ALPR database and GitHub right now? */
    private fun networkTest(): String = buildString {
        val s = Engine.snapshot
        val la = s.myLat ?: 33.92; val lo = s.myLon ?: -84.84
        val tile = Tiles.around(la, lo, 10.0, TileManager.Z).first()
        // Each service lists its servers in the order the app tries them; the Overpass fallback counts as reachable.
        val checks = listOf(
            "Map tiles (OpenFreeMap)" to listOf(TileManager.url(tile)),
            "ALPR data (Overpass)" to AlprLogic.OVERPASS_HOSTS.map { AlprLogic.probeUrl(it) },
            "Updates (GitHub)" to listOf(UpdateCheck.LATEST_URL),
        )
        var okCount = 0
        var viaFallback = 0
        for ((name, urls) in checks) {
            val probes = ArrayList<AlprLogic.Probe>()
            for (url in urls) {
                val t0 = System.nanoTime()
                val p = try {
                    val bytes = TileManager.httpGet(url)
                    AlprLogic.Probe(url, (System.nanoTime() - t0) / 1_000_000, bytes.size, null)
                } catch (e: Exception) {
                    AlprLogic.Probe(url, (System.nanoTime() - t0) / 1_000_000, 0, e.message ?: e.javaClass.simpleName)
                }
                probes += p
                if (p.error == null) break
            }
            val (ok, line) = AlprLogic.probeLine(probes)
            if (ok) okCount++
            if (ok && probes.size > 1) viaFallback++
            append(name).append(": ").append(line).append('\n')
        }
        when (okCount) {
            0 -> append("\nNothing reachable: AirScope has no internet. On GrapheneOS check the app's Network permission; also Data Saver, VPN or airplane mode.")
            checks.size -> append(if (viaFallback > 0) "\nAll reachable ($viaFallback via a fallback server)." else "\nAll reachable.")
            else -> append("\nSome services are down or blocked; the rest work. Saved map tiles still work offline.")
        }
    }

    /** Save the map around you to the phone so it works with no signal. */
    /** Georgia data (K, 2026-12-22): what is on the phone, and a button to fetch or refresh it. */
    private fun showStatewide() {
        val geo = Engine.geo
        val sb = StringBuilder()
        sb.append(geo.statewideSummary()).append("\n\n")
        sb.append("Every surveillance device, speed camera and police station that OpenStreetMap volunteers have mapped inside ")
        sb.append("Georgia (plus a sliver of the neighbouring states), kept on the phone so the map and the alerts work across the ")
        sb.append("whole state, not only within 8 km of where you are.\n\n")
        sb.append("Alerts: ALPR cameras, gunshot detectors and speed cameras. Shown but silent: CCTV, traffic cameras, guard posts, ")
        sb.append("police stations.\n\n")
        sb.append("Honest limit: a street with no marker is not a street with no camera; it is a street nobody has mapped yet. ")
        sb.append("The data refreshes by itself once a week over Wi-Fi (9 downloads, one per part of the state).")
        val running = geo.statewideFetching
        AlertDialog.Builder(this).setTitle("Georgia cameras & police")
            .setMessage(sb.toString())
            .setPositiveButton(if (running) "DOWNLOADING…" else if (geo.statewide.isEmpty()) "DOWNLOAD NOW" else "REFRESH NOW") { _, _ ->
                if (!running) toast(if (geo.fetchStatewide("asked from MORE")) "Downloading Georgia data: MORE shows the progress" else "Tap START first (the download runs with the scan engine)")
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showOfflineMap() {
        val s = Engine.snapshot
        val la = s.myLat; val lo = s.myLon
        if (la == null || lo == null) { toast("Needs your GPS position: tap START, wait for a fix, then try again"); return }
        val tm = Engine.geo.tiles(this)
        val options = listOf(5_000.0, 15_000.0, 30_000.0)
        val labels = options.map { r ->
            val n = Tiles.around(la, lo, r, TileManager.Z).size
            "${(r / 1609).toInt()} mi around here · $n tiles · about ${(n * 70 / 1024).coerceAtLeast(1)} MB"
        }
        AlertDialog.Builder(this).setTitle("Offline map (Wi-Fi recommended)")
            .setItems(labels.toTypedArray()) { _, which ->
                val radius = options[which]
                val msg = text("Starting…", 13f, Color.LTGRAY).apply { setPadding(dp(18), dp(12), dp(18), dp(8)) }
                var cancel = false
                val prog = AlertDialog.Builder(this).setTitle("Saving map").setView(msg)
                    .setNegativeButton("Cancel") { _, _ -> cancel = true }.setCancelable(false).show()
                Thread {
                    val failed = tm.downloadArea(la, lo, radius, { done, total, fail ->
                        ui.post { msg.text = "$done of $total tiles" + if (fail > 0) " · $fail failed" else "" }
                    }, { cancel })
                    ui.post {
                        if (!isDestroyed) prog.dismiss()
                        toast(if (cancel) "Stopped" else if (failed == 0) "Map saved: it now works here with no signal" else "Saved, but $failed tiles failed: try again on Wi-Fi")
                    }
                }.apply { isDaemon = true }.start()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    /** Stop scanning, GPS, HUD and the notification, then close: nothing keeps running. */
    private fun exitApp() {
        Prefs.putBool(this, "was_running", false)
        if (Engine.running) ScanService.stop(this)
        finishAndRemoveTask()
    }

    private fun showUpdates() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(8), dp(18), 0) }
        val build = try { Updater.installedBuild(this) } catch (_: Exception) { 0L }
        val stable = Updater.signingKind(this) == "stable"
        box.addView(text("Installed build: $build\nSource: github.com/${UpdateCheck.OWNER}/${UpdateCheck.REPO} (Releases)\n" +
            "Checks every ~6 hours when online. Installs by itself, without asking, when you leave the app or stop " +
            "scanning, never while you're using it. No password needed.", 12.5f, Color.LTGRAY))
        box.addView(text(
            if (stable) "\n✓ Signed with your permanent key: this install can update itself."
            else "\n⚠ This install was signed with a one-time key, so it can't update itself. After GitHub has the " +
                "AIRSCOPE_SIGNING_SEED secret (SET SECRET), uninstall AirScope once and install the newest build from RELEASES.",
            12.5f, if (stable) Ui.GREEN else Ui.AMBER,
        ))
        if (!stable) box.addView(row(
            button("SET SECRET") { openUrl(Updater.SECRET_URL) },
            button("RELEASES") { openUrl(Updater.RELEASES_URL) },
        ))
        if (Prefs.getString(this, Updater.PREF_RESULT).contains("private")) {
            box.addView(text(
                "\nThe GitHub repo is private: REPO SETTINGS → scroll to Danger Zone → Change visibility → Public. " +
                    "Then the app can download updates with no token or password.",
                12f, Color.LTGRAY,
            ))
            box.addView(row(button("REPO SETTINGS") { openUrl(Updater.REPO_SETTINGS_URL) }))
        }
        val result = text("Last result: " + Prefs.getString(this, Updater.PREF_RESULT, "never checked"), 12.5f, Ui.AMBER)
        box.addView(result)
        val d = AlertDialog.Builder(this)
            .setTitle("Updates")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Check now", null)
            .setNegativeButton("Close", null)
            .create()
        d.setOnShowListener {
            val btn = d.getButton(AlertDialog.BUTTON_POSITIVE)
            btn.setOnClickListener {
                result.text = "Checking…"
                btn.isEnabled = false
                Updater.checkAsync(this, manual = true) { msg ->
                    ui.post { result.text = "Result: $msg"; btn.isEnabled = true }
                }
            }
        }
        d.show()
    }

    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
            toast("No browser found to open $url")
        }
    }

    /** "What am I looking at?": the screen explained in plain words, top to bottom (K: "more user friendly and helpful"). */
    private fun showGuide() {
        if (isFinishing || isDestroyed) return
        val msg = """
            |THE SENTENCE AT THE TOP
            |AirScope's honest summary of right now: where you seem to be, how busy the air is, and whether anything is following you. Cyan = calm, amber = worth a look, red = act (something follows you, an attack tool, or a fake copy of a network you know). "So far" means not enough ground covered yet to judge.
            |
            |THE NUMBERS LINE
            |WIFI / BLE = how many networks and Bluetooth devices are heard. HIGH = how many scored high. "located 3/9" = how many the app has placed on the map (it needs you to move; a phone can't tell direction standing still). GPS ±5 m = how sure the position is. "Walk / Drive / Home mode" picks itself; MORE → Mode pins one.
            |
            |COLOURS IN THE LIST
            |Green = ordinary. Amber = medium: a tracker, an open network, something that keeps turning up. Red = high. Violet = a mapped camera or police station from OpenStreetMap. Dim rows are outside your scan radius (still tracked, never alerting).
            |
            |THE CHIPS
            |Filters: ALL, PHONES, WEAR/AUDIO, TRACKERS, CAMS/IOT, VEHICLES, DRONES, POLICE/EMS/ALPR, NETWORKS, SECURITY. The 🔍 searches names, makers and addresses.
            |
            |THE MAP
            |You are the cyan dot; the ring is how sure the fix is. Solid marks are placed devices, hollow ones are at their estimated distance in an unknown direction. ◎ follows you; N / ⬆ switches between north-up and heading-up; + / − zoom. Drag, pinch, twist. The view button cycles RADAR, MAP, 3D and DRIVE.
            |
            |THE BUTTONS
            |START/STOP the scan (STOP writes a trip report). ENV: how far signals carry (auto picks open / outdoor, home / indoor, office / dense or inside a car). R: scan radius (devices beyond it are dimmed and never alert). LOG: the timeline. WI-FI / BLE switch that radio's scanning off. HUD: a page for an iPhone on the same Wi-Fi. MORE: everything else.
            |
            |TAP A ROW to track that device (the bar above the list tells you what to do to place it). LONG-PRESS a row for every fact the app has, and to mark it as yours or ignored.
            |
            |AirScope only listens. It never connects to, probes or transmits to anything.
        """.trimMargin()
        AlertDialog.Builder(this).setTitle("What am I looking at?").setMessage(msg).setPositiveButton("Got it", null).show()
    }

    private fun showAbout() {
        AlertDialog.Builder(this).setTitle("About AirScope").setMessage(
            "Passive Wi-Fi + Bluetooth observer. It only listens; it never connects, jams or transmits to other devices.\n\n" +
                "Map:\n• Phones can't measure the direction of a radio signal. AirScope places a device on the map by " +
                "measuring it from several GPS spots as you walk or drive (hollow = not located yet, solid = located ±error circle).\n" +
                "• Mapped ALPRs and Remote ID drones are placed at their exact positions.\n\nLimits:\n" +
                "• Distance from signal strength is an estimate (shown as a range). Wi-Fi RTT gives real distance for access points that support it.\n" +
                "• Android can't see Wi-Fi probe requests, so some Flock cameras are invisible over the air: mapped ALPR alerts (OpenStreetMap/DeFlock) cover those.\n" +
                "• With the screen off Android pauses unfiltered BLE scans; trackers, Flock BLE, Raven and Remote ID keep working.\n\n" +
                "Vendor DB: ${Engine.dbStatus}\n\n" +
                "Credits: Flock/Raven signatures from flock-you-esp32 (Apache-2.0) and the research it credits; ALPR map data © OpenStreetMap contributors (ODbL).",
        ).setPositiveButton("OK", null).show()
    }

    private fun export() {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val s = Engine.snapshot
        try {
            saveToDownloads("airscope_devices_$stamp.csv", Exporter.devicesCsv(s.devices))
            saveToDownloads("airscope_timeline_$stamp.csv", Exporter.timelineCsv(s.timeline))
            saveToDownloads("airscope_session_$stamp.csv", Exporter.sessionCsv(Engine.session))
            toast("Saved 3 CSV files to Downloads/AirScope")
        } catch (e: Exception) {
            toast("Export failed: ${e.message}")
        }
    }

    private fun saveToDownloads(name: String, content: String, mime: String = "text/csv") {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/AirScope")
        }
        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw IllegalStateException("could not create file")
        (contentResolver.openOutputStream(uri) ?: throw IllegalStateException("could not open file")).use {
            it.write(content.toByteArray(Charsets.UTF_8))
        }
    }

    private fun select(key: String) {
        selectedKey = if (selectedKey == key) null else key
        lastListVersion = -1
    }

    private fun showDetails(d: DeviceView) {
        val msg = buildString {
            appendLine("Type: ${d.category.label}")
            if (d.vendor.isNotBlank()) appendLine("Maker: ${d.vendor}")
            if (d.name.isNotBlank()) appendLine("Broadcast name: ${d.name}")
            if (d.owner.isNotBlank()) appendLine("Owner (by its name): ${d.owner}")
            if (d.kind != Kind.MAP) appendLine("Signal: ${d.rssi} dBm now · ${d.avg} dBm smoothed")
            appendLine("Distance: ~${fmtDistUnit(d.dist)} (likely ${fmtDistRange(d.lo, d.hi)})")
            appendLine("Method: ${d.distSrc}")
            if (d.kind != Kind.MAP) appendLine(
                if (d.located) String.format(Locale.US, "Map position: %.5f, %.5f (±%d m, from %d spots)", d.lat, d.lon, d.errM.toInt(), d.spots)
                else "Map position: not located yet (measured from ${d.spots} spots, moved ${d.spreadM.toInt()} m)",
            )
            if (d.kind != Kind.MAP) appendLine("Seen for: ${d.ageSec / 60} min ${d.ageSec % 60} s")
            appendLine("Score: ${d.score} (${d.level})")
            if (d.facts.isNotEmpty()) {
                appendLine()
                d.facts.forEach { appendLine("${it.first}: ${it.second}") }
            }
            if (d.flags.isNotEmpty()) {
                appendLine()
                d.flags.forEach { appendLine("• $it") }
            }
        }
        val b = AlertDialog.Builder(this)
            .setTitle((if (d.priority > 0) "★ " else if (d.priority < 0) "🔇 " else "") + d.title)
            .setMessage(msg)
            .setPositiveButton("Track") { _, _ -> selectedKey = d.key; lastListVersion = -1 }
            .setNegativeButton("Close", null)
        if (d.kind != Kind.MAP) {
            b.setNeutralButton("Options…") { _, _ -> showDeviceOptions(d) }
        }
        b.show()
    }

    /** Per-device choices: watch (top of list, always alerts), ignore (muted), mine, copy ID. */
    private fun showDeviceOptions(d: DeviceView) {
        val items = arrayOf(
            if (d.priority > 0) "★ Stop watching" else "★ Watch this device (top of list, always alert)",
            if (d.priority < 0) "🔇 Un-ignore" else "🔇 Ignore this device (mute, no alerts)",
            if (d.trusted) "Unmark as mine" else "Mark as mine (it's my own gear)",
            "Copy ID / name",
        )
        AlertDialog.Builder(this).setTitle(d.title.take(30)).setItems(items) { _, which ->
            when (which) {
                0 -> { Engine.setPriority(d.key, if (d.priority > 0) 0 else 1); toast(if (d.priority > 0) "No longer watching" else "Watching: it stays at the top and alerts whenever it appears") }
                1 -> { Engine.setPriority(d.key, if (d.priority < 0) 0 else -1); toast(if (d.priority < 0) "Un-ignored" else "Ignored: no alerts, listed at the bottom") }
                2 -> Engine.setTrusted(d.key, !d.trusted)
                3 -> { getSystemService(android.content.ClipboardManager::class.java)?.setPrimaryClip(android.content.ClipData.newPlainText("device", "${d.title} ${d.id}")); toast("Copied") }
            }
            lastListVersion = -1
        }.show()
    }

    // ---------- rendering ----------

    private fun refresh() {
        val s = Engine.snapshot
        // A scan just ended (STOP here, or from the notification with the app on screen): open its report once.
        Engine.lastTrip?.let { r -> if (r !== shownTrip && !s.scanning) { shownTrip = r; showTrip(r) } }
        val q = searchQuery
        val vis = s.devices.filter { mode.matches(it) && (q.isEmpty() || matchesQuery(it, q)) }
        radar.searchQuery = q
        radar.update(s, Engine.geo.chunks, selectedKey, Engine.geo.origin)
        if (radar.scanRadiusM != Engine.radiusM) radar.zoomToRadius(Engine.radiusM) // the engine may have switched mode by itself
        headingTracker.updateLocation(s.myLat, s.myLon)
        headingTracker.updateMotion(kotlin.math.hypot(s.myVx, s.myVy), s.myCourse, s.myAccM)
        Engine.heading = headingTracker.facing
        Engine.headingAcc = headingTracker.facingAcc
        if (headingTracker.needsCalibration && System.currentTimeMillis() - lastCalToast > 300_000L) {
            lastCalToast = System.currentTimeMillis()
            toast("Compass is unsure: wave the phone in a figure-8 a few times")
        }

        val line = StatusLine.fromSnapshot(s, Engine.hereName, Engine.tripMovedM, settingKnown = Engine.envAuto && s.hasFix)
        setIfChanged(voice, line.text)
        voice.setTextColor(when (line.tone) { StatusLine.Tone.ALERT -> Ui.RED; StatusLine.Tone.WATCH -> Ui.AMBER; StatusLine.Tone.CALM -> Ui.CYAN })

        val wifiN = s.devices.count { it.kind == Kind.WIFI }
        val bleN = s.devices.count { it.kind == Kind.BLE }
        val police = s.devices.count { it.category == Category.POLICE }
        val sb = StringBuilder()
        sb.append(if (s.scanning) "● SCANNING" else "○ IDLE")
        sb.append("  WIFI $wifiN  BLE $bleN  HIGH ${s.devices.count { it.level == Level.HIGH }}")
        if (police > 0) sb.append("  POLICE $police")
        sb.append("\n").append(mode.label).append(": ").append(vis.size).append(" · ").append(if (Engine.envAuto) "auto: " + Engine.env.label.lowercase() else Engine.env.label)
        sb.append(" · ").append(Engine.scanMode.label).append(" mode").append(if (Engine.modeAuto) "" else " (pinned)")
        sb.append(" · ").append(when {
            s.hasFix -> "GPS ±${fmt1(s.myAccM)} m"
            s.myRough -> "no GPS fix · " + s.posStatus.ifEmpty { "rough position ±${fmtDistUnit(s.myAccM)}" }
            else -> "no GPS"
        })
        if (s.gnss.isNotEmpty()) sb.append(" · ").append(s.gnss)
        if (s.scanning && !s.hasFix && !s.myRough && s.posStatus.isNotEmpty()) sb.append("\n").append(s.posStatus)
        val spd = kotlin.math.hypot(s.myVx, s.myVy)
        if (spd > 1.5) sb.append(" · ").append((spd * 2.23694).toInt()).append(" mph")
        val located = vis.count { it.located && it.kind != Kind.MAP }
        if (vis.isNotEmpty()) sb.append(" · located $located/${vis.count { it.kind != Kind.MAP }}")
        if (Engine.alprOn && (mode == Mode.POLICE || mode == Mode.ALL) && s.alprStatus.isNotEmpty()) {
            sb.append(" · ALPR map: ").append(s.alprStatus)
            if (Engine.geo.statewide.isNotEmpty()) sb.append(" · GA area ").append(String.format(Locale.US, "%,d", Engine.geo.statewide.size))
        }
        if (Engine.hudOn && s.scanning) {
            val now = System.currentTimeMillis()
            if (now - hudUrlAt > 10_000) { hudUrlAt = now; hudUrl = ScanService.hudUrls().firstOrNull() }
            hudUrl?.let { sb.append("\nHUD ").append(it) }
        }
        if (s.scanning && s.mapStatus.isNotEmpty() && radar.viewMode != MapView3D.ViewMode.RADAR) sb.append("\nMap: ").append(s.mapStatus.take(70))
        headingTracker.label()?.let { sb.append("\n").append(it) }
        s.warning?.let { sb.append("\n⚠ ").append(it) }
        setIfChanged(status, sb.toString())
        status.setTextColor(if (s.warning != null) Ui.AMBER else Ui.DIM)

        btnScan.text = if (s.scanning) "STOP" else "START"
        btnView.text = radar.viewMode.label
        btnCompass.text = if (radar.headingUp) "⬆" else "N"
        btnEnv.text = if (Engine.envAuto) "ENV:AUTO" else "ENV:" + Engine.env.name
        btnRadius.text = Engine.radiusLabel()
        btnLog.text = if (showTimeline) "RADAR" else "LOG"
        btnWifi.alpha = if (Engine.wifiOn) 1f else 0.4f
        btnBle.alpha = if (Engine.bleOn) 1f else 0.4f
        btnHud.alpha = if (Engine.hudOn) 1f else 0.4f

        updateTrack(s)
        val now = System.currentTimeMillis()
        if (s.version != lastListVersion && now - lastListAt > 900) {
            lastListVersion = s.version
            lastListAt = now
            adapter.items = if (showTimeline) s.timeline else vis
            adapter.notifyDataSetChanged()
            val empty = when {
                showTimeline -> if (s.timeline.isEmpty()) "No log lines yet: the timeline fills as devices appear, come back or score higher." else null
                vis.isNotEmpty() -> null
                s.devices.isNotEmpty() && q.isNotEmpty() -> "Nothing matches \"$q\": tap the 🔍 chip's ✕ to clear the search."
                s.devices.isNotEmpty() -> "Nothing heard fits this chip: tap ALL to see everything."
                !s.scanning -> "Nothing listed: tap START. Wi-Fi networks show after the first scan, Bluetooth devices at once; tap a row to track it."
                !Engine.wifiOn && !Engine.bleOn -> "Both radios are switched off here (WI-FI and BLE buttons): nothing can be listed."
                !Engine.wifiOn -> "Wi-Fi rows are switched off (WI-FI button); no Bluetooth device heard yet."
                !Engine.bleOn -> "Bluetooth rows are switched off (BLE button); no Wi-Fi network heard yet."
                missingRuntime().isNotEmpty() -> "A permission is missing, so Android hides scan results: MORE → Setup & permissions."
                else -> "Listening… Wi-Fi networks show after the first scan (a few seconds; Android may throttle them), Bluetooth devices at once."
            }
            setIfChanged(emptyLine, empty ?: "")
            emptyLine.visibility = if (empty == null) View.GONE else View.VISIBLE
        }
    }

    private fun updateTrack(s: Snapshot) {
        val d = selectedKey?.let { k -> s.devices.firstOrNull { it.key == k } }
        if (d == null) {
            trackBarText = if (selectedKey != null) "Signal lost: keep moving slowly, or tap another device" else
                "Tap a device to track it · long-press a row for full details"
            trackBar.setTextColor(Ui.DIM)
            return
        }
        if (d.kind == Kind.MAP) {
            val b = d.bearing!!.toDouble()
            trackBarText = "TRACK ${d.title.take(22)}  ${fmtDistUnit(d.dist)} ${Geo.cardinal16(b)}  ${guidance(s, b)}\n" +
                "Exact mapped position (OpenStreetMap)"
            trackBar.setTextColor(Ui.VIOLET)
            return
        }
        val bars = ((d.avg + 100).coerceIn(0, 70) * 12) / 70
        val ca = d.candA; val cb = d.candB
        val where = when {
            d.located && d.bearing != null -> {
                val b = d.bearing.toDouble()
                "${fmtDistUnit(d.dist)} ${Geo.cardinal16(b)} ±${d.errM.toInt()} m · ${guidance(s, b)}"
            }
            !s.hasFix -> "needs GPS to place on the map"
            ca != null && cb != null && s.myLat != null && s.myLon != null -> {
                val da = Geo.distanceM(s.myLat, s.myLon, ca.first, ca.second); val ba = Geo.bearingDeg(s.myLat, s.myLon, ca.first, ca.second)
                val db = Geo.distanceM(s.myLat, s.myLon, cb.first, cb.second); val bb = Geo.bearingDeg(s.myLat, s.myLon, cb.first, cb.second)
                "2 possible spots: ${fmtDistUnit(da)} ${Geo.cardinal16(ba)} or ${fmtDistUnit(db)} ${Geo.cardinal16(bb)} · walk sideways to settle it"
            }
            d.moving -> "it's moving (or being carried): no fixed spot, follow the signal strength"
            d.followM > 300 -> "moving with you (${fmtDistUnit(d.followM)} so far)"
            else -> "direction unknown: walk ~${maxOf(10, (d.dist * 0.4).toInt())} m around (moved ${d.spreadM.toInt()} m, ${d.spots} spots)"
        }
        trackBarText = "TRACK ${d.title.take(20)}  ${d.avg}dBm  ~${fmtDistUnit(d.dist)} (${fmtDistRange(d.lo, d.hi)})\n" +
            "[" + "█".repeat(bars) + "░".repeat(12 - bars) + "] " + where
        trackBar.setTextColor(Ui.levelColor(d.level))
    }

    /** Turn guidance toward a bearing: clock position when driving, "turn left 30°" when on foot. */
    private fun guidance(s: Snapshot, bearing: Double): String {
        val crs = s.myCourse
        if (kotlin.math.hypot(s.myVx, s.myVy) > 5.0 && crs != null) return "at ${HeadingMath.clock(bearing, crs)} o'clock"
        val f = headingTracker.facing ?: return ""
        return HeadingMath.turn(bearing, f, headingTracker.facingAcc)
    }

    private var trackBarText: String
        get() = trackBar.text.toString()
        set(v) { setIfChanged(trackBar, v) }

    private fun setIfChanged(tv: TextView, v: String) { if (tv.text.toString() != v) tv.text = v }

    private fun deviceLine(d: DeviceView): String {
        val icon = when (d.kind) { Kind.WIFI -> "●"; Kind.BLE -> "◆"; Kind.MAP -> "■" }
        val sig = if (d.kind == Kind.MAP) "map" else "${d.avg}dBm"
        val flags = if (d.flags.isEmpty()) "" else "\n   ! " + d.flags.take(3).joinToString("; ")
        val again = if (d.againMark.isNotEmpty()) "${d.againMark} " else ""
        val pri = if (d.priority > 0) "★ " else if (d.priority < 0) "🔇 " else ""
        val out = if (!d.inRadius) " (outside radius)" else ""
        val who = if (d.owner.isNotBlank()) " · 👤 ${d.owner.take(16)}" else ""
        return "$icon $pri$again${d.title.take(34)}$out\n   ${sig.padEnd(7)} ~${fmtDistUnit(d.dist)} (${fmtDistRange(d.lo, d.hi)})  " +
            "${d.category.short}${if (d.vendor.isNotBlank() && !d.title.contains(d.vendor)) " · " + d.vendor.take(18) else ""}$who  [${d.score}]$flags"
    }

    private inner class RowAdapter : BaseAdapter() {
        var items: List<Any> = emptyList()
        private val selectedRowBg by lazy { Neon.CutCorner(Neon.MAGENTA, Ui.SELECT_BG, dp(1).toFloat(), dp(5).toFloat()) }
        override fun getCount() = items.size
        override fun getItem(position: Int): Any = items[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val tv = (convertView as? TextView) ?: TextView(this@MainActivity).apply {
                typeface = Typeface.MONOSPACE
                textSize = 11.5f
                setPadding(dp(4), dp(6), dp(4), dp(6))
            }
            when (val item = items[position]) {
                is DeviceView -> {
                    tv.tag = item
                    tv.text = deviceLine(item)
                    tv.setTextColor(if (item.kind == Kind.MAP) Ui.VIOLET else Ui.levelColor(item.level))
                    tv.alpha = if (!item.inRadius || item.priority < 0) 0.45f else 1f
                    tv.background = if (item.key == selectedKey) selectedRowBg else null
                }
                is DeviceStore.LogEntry -> {
                    tv.tag = null
                    tv.text = "${timeFmt.format(Date(item.time))} ${item.tag.padEnd(6)} ${item.text}"
                    tv.setTextColor(when (item.tag) { "HIGH" -> Ui.RED; "MEDIUM" -> Ui.AMBER; "SYS" -> Ui.CYAN; else -> Ui.DIM })
                    tv.setBackgroundColor(Color.TRANSPARENT)
                }
            }
            return tv
        }
    }

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG)
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        if (Build.VERSION.SDK_INT >= 30) {
            @Suppress("DEPRECATION") window.setDecorFitsSystemWindows(false)
            root.setOnApplyWindowInsetsListener { v, insets ->
                val b = insets.getInsets(WindowInsets.Type.systemBars())
                v.setPadding(b.left + dp(10), b.top + dp(8), b.right + dp(10), b.bottom + dp(8))
                WindowInsets.CONSUMED
            }
        }

        val titleRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val titleView = text("", 17f, Ui.CYAN, bold = true).apply {
            text = Neon.title(); letterSpacing = 0.03f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(0, dp(4), 0, dp(4))
        }
        Neon.glow(titleView, Ui.CYAN)
        titleRow.addView(titleView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        titleRow.addView(TextView(this).apply {
            text = "?"; textSize = 13f; typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD); gravity = Gravity.CENTER
            setTextColor(Neon.MAGENTA); background = Neon.button(this@MainActivity, Neon.MAGENTA)
            contentDescription = "What am I looking at?"
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info); info.className = Button::class.java.name
                }
            }
            setOnClickListener { showGuide() }
        }, LinearLayout.LayoutParams(dp(30), dp(30)))
        // A 48 dp touch target around the 30 dp mark
        titleRow.post { val b = titleRow.getChildAt(1); val r = android.graphics.Rect(); b.getHitRect(r); r.inset(-dp(9), -dp(9)); titleRow.touchDelegate = android.view.TouchDelegate(r, b) }
        root.addView(titleRow)
        // One plain sentence: what the radar thinks right now (StatusLine.kt); the figures follow underneath.
        voice = text(StatusLine.idle().text, 13f, Ui.CYAN).apply { setPadding(0, dp(2), 0, dp(2)) }
        root.addView(voice)
        status = text("", 11.5f, Ui.DIM)
        root.addView(status)

        // Mode chips
        val chipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(4), 0, dp(2)) }
        for (m in Mode.values()) {
            val chip = TextView(this).apply {
                text = m.label
                textSize = 11f
                typeface = Typeface.MONOSPACE
                gravity = Gravity.CENTER
                setPadding(dp(10), dp(6), dp(10), dp(6))
                setOnClickListener { setMode(m) }
            }
            chips[m] = chip
            styleChip(chip, m == mode)
            chipRow.addView(chip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(6) })
        }
        // Search chip at the front: tap to type a term (name, maker, MAC, keyword, cat:tracker)
        val searchChip = TextView(this).apply {
            text = "🔍"; textSize = 11f; typeface = Typeface.MONOSPACE; gravity = Gravity.CENTER
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setOnClickListener { showSearch() }
        }
        styleChip(searchChip, false)
        chipRow.addView(searchChip, 0, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(6) })
        this.searchChip = searchChip
        root.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chipRow) })

        radar = MapView3D(this).apply {
            onSelect = { d -> select(d.key) }
            mode = this@MainActivity.mode
        }
        val mapBox = FrameLayout(this)
        mapBox.addView(radar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        mapBox.addView(Neon.Scanlines(this), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val tools = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun mapBtn(t: String, onClick: () -> Unit) = TextView(this).apply {
            text = t; textSize = 16f; gravity = Gravity.CENTER; setTextColor(Ui.CYAN)
            background = Neon.panel(this@MainActivity)
            setOnClickListener { onClick() }
        }.also { tools.addView(it, LinearLayout.LayoutParams(dp(40), dp(40)).apply { bottomMargin = dp(8) }) }
        mapBtn("◎") { radar.follow = true; toast("Following your position") }
        btnCompass = mapBtn("N") {
            toast(if (radar.cycleOrientation()) "Map turns with you (heading up)" else "North up")
        }
        mapBtn("＋") { radar.zoomBy(0.6) }
        mapBtn("－") { radar.zoomBy(1.6) }
        mapBox.addView(tools, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.TOP).apply {
            topMargin = dp(6); rightMargin = dp(4)
        })
        root.addView(mapBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.35f))

        trackBar = text("", 12f, Ui.DIM).apply { setPadding(0, dp(4), 0, dp(4)) }
        root.addView(trackBar)

        btnScan = button("START") { toggleScan() }
        btnView = button("3D") {
            val m = radar.cycleView()
            Prefs.putString(this, "view_mode", m.name)
            toast(when (m) {
                MapView3D.ViewMode.RADAR -> "Radar: devices by distance, no street map"
                MapView3D.ViewMode.MAP -> "Street map (flat)"
                MapView3D.ViewMode.CITY -> "3D city: two-finger drag up/down to tilt, twist to rotate"
                MapView3D.ViewMode.DRIVE -> "Drive: turns with the road, zooms with speed, looks ahead"
            })
        }
        btnEnv = button("ENV") { cycleEnv() }
        btnRadius = button("RADIUS") { cycleRadius() }
        btnRadius.setOnLongClickListener { pickRadius(); true }
        btnLog = button("LOG") { showTimeline = !showTimeline; lastListVersion = -1 }
        root.addView(row(btnScan, btnView, btnEnv, btnRadius, btnLog))

        btnWifi = button("WI-FI") { Engine.wifiOn = !Engine.wifiOn; Prefs.save(this) }
        btnBle = button("BLE") { Engine.bleOn = !Engine.bleOn; Prefs.save(this) }
        btnHud = button("HUD") { toggleHud() }
        val btnMore = button("MORE ▾") {}
        btnMore.setOnClickListener { showMore(it) }
        root.addView(row(btnWifi, btnBle, btnHud, btnMore))

        list = ListView(this).apply {
            divider = ColorDrawable(Ui.GRID)
            dividerHeight = 1
            adapter = this@MainActivity.adapter
            setOnItemClickListener { _, v, _, _ -> (v.tag as? DeviceView)?.let { select(it.key) } }
            setOnItemLongClickListener { _, v, _, _ ->
                (v.tag as? DeviceView)?.let { tapped ->
                    showDetails(Engine.snapshot.devices.firstOrNull { it.key == tapped.key } ?: tapped)
                }
                true
            }
        }
        emptyLine = text("", 12f, Ui.DIM).apply { setPadding(0, dp(6), 0, dp(6)); visibility = View.GONE }
        root.addView(emptyLine)
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        return root
    }

    // ---------- view helpers ----------

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun styleChip(v: TextView, on: Boolean) {
        v.setTextColor(if (on) Ui.BG else Ui.CYAN)
        v.background = Neon.button(this, Ui.CYAN, filled = on)
    }

    private fun text(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s
        textSize = size
        setTextColor(color)
        typeface = if (bold) Typeface.create(Typeface.MONOSPACE, Typeface.BOLD) else Typeface.MONOSPACE
    }

    private fun button(label: String, onClick: () -> Unit): Button = Button(this).apply {
        text = label
        setTextColor(Ui.CYAN)
        textSize = 11f
        typeface = Typeface.MONOSPACE
        isAllCaps = true
        letterSpacing = 0.05f
        background = Neon.button(this@MainActivity, Ui.CYAN)
        minHeight = 0; minimumHeight = 0; minWidth = 0; minimumWidth = 0
        setPadding(dp(4), dp(8), dp(4), dp(8))
        setOnClickListener { onClick() }
    }

    private fun row(vararg views: View): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, dp(3), 0, dp(3))
        views.forEachIndexed { i, v ->
            val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            if (i > 0) lp.leftMargin = dp(6)
            addView(v, lp)
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
