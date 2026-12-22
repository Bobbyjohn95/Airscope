package com.k.airscope

import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Self-updater: checks the GitHub repo's latest release, downloads AirScope.apk, verifies it is
 * the same app signed with the same key, then installs it with Android's PackageInstaller.
 * A private repo needs a read-only GitHub token, stored only on this phone.
 */
object Updater {
    private const val JOB_ID = 4242
    const val PREF_TOKEN = "gh_token"
    const val PREF_RESULT = "update_result"
    const val PREF_LAST = "update_last_check"

    fun installedBuild(ctx: Context): Long =
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode

    /** "stable" (key from the AIRSCOPE_SIGNING_SEED secret), "onetime", or "unknown" (builds before 6). */
    fun signingKind(ctx: Context): String = try {
        @Suppress("DEPRECATION")
        ctx.packageManager.getApplicationInfo(ctx.packageName, PackageManager.GET_META_DATA)
            .metaData?.getString("airscope.signing") ?: "unknown"
    } catch (_: Exception) { "unknown" }

    val SECRET_URL = "https://github.com/${UpdateCheck.OWNER}/${UpdateCheck.REPO}/settings/secrets/actions/new"
    val RELEASES_URL = "https://github.com/${UpdateCheck.OWNER}/${UpdateCheck.REPO}/releases"
    /** Repo settings: "Change visibility" (to Public) is at the bottom, in the Danger Zone. */
    val REPO_SETTINGS_URL = "https://github.com/${UpdateCheck.OWNER}/${UpdateCheck.REPO}/settings"

    /** A token saved by an older version (private-repo fallback); spaces/line breaks stripped. */
    fun cleanToken(s: String): String = s.filterNot { it.isWhitespace() }

    fun schedule(ctx: Context) {
        val js = ctx.getSystemService(JobScheduler::class.java) ?: return
        if (js.getPendingJob(JOB_ID) != null) return
        val job = JobInfo.Builder(JOB_ID, ComponentName(ctx, UpdateJobService::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPeriodic(6 * 60 * 60 * 1000L)
            .setPersisted(true)
            .build()
        try { js.schedule(job) } catch (_: Exception) { }
    }

    private const val BUSY = "Already checking…"
    private const val PREF_PENDING_BUILD = "update_pending_build"
    private val busy = java.util.concurrent.atomic.AtomicBoolean(false)

    /** True while the AirScope screen is in front of you: updates wait so the app never closes on you. */
    @Volatile var uiVisible = false
    /** Called (any thread) when a verified update is ready to install; MainActivity shows the restart notice. */
    @Volatile var onReady: ((Int) -> Unit)? = null

    /** The downloaded, verified build waiting to install (0 = none): newer than what runs, file still here. */
    fun pendingBuild(ctx: Context): Int {
        val b = Prefs.getLong(ctx, PREF_PENDING_BUILD).toInt()
        if (b <= 0 || b <= installedBuild(ctx)) return 0
        return if (File(updatesDir(ctx), "AirScope-$b.apk").exists()) b else 0
    }

    /** A build whose install session has been committed: never commit it twice (installPendingAsync after onStop). */
    @Volatile var committedBuild = 0

    /**
     * Can the pending build be installed right now? Null when yes, else the reason, WITHOUT touching anything: the
     * in-app button checks this before it stops a scan, so a refused install never leaves the scan off.
     */
    fun installProblem(ctx: Context): String? {
        val app = ctx.applicationContext
        val build = pendingBuild(app)
        if (build <= 0) return "No update is waiting"
        if (!app.packageManager.canRequestPackageInstalls()) return "Allow \"Install unknown apps\" for AirScope first"
        if (busy.get()) return "An update check is still running; try again in a moment"
        return verify(app, File(updatesDir(app), "AirScope-$build.apk"), build)
    }

    /** The one-line notice shown in the app and the notification while an update waits. */
    fun readyText(build: Int, scanning: Boolean): String =
        "AirScope build $build is downloaded and checked. Close AirScope and open it again to install it" +
            (if (scanning) " (the scan stops first; its trip report arrives as a notification)." else ".")

    fun checkAsync(ctx: Context, manual: Boolean, done: ((String) -> Unit)? = null) {
        val app = ctx.applicationContext
        Thread {
            val msg = try { check(app, manual) } catch (e: Exception) { "Update check failed: ${e.message}" }
            if (msg != BUSY) Prefs.putString(app, PREF_RESULT, msg)
            done?.invoke(msg)
        }.apply { isDaemon = true }.start()
    }

    /** Blocking. Returns a human-readable result. Only one check/install runs at a time. */
    fun check(ctx: Context, manual: Boolean): String {
        if (!busy.compareAndSet(false, true)) return BUSY
        try {
            return checkLocked(ctx, manual)
        } finally {
            busy.set(false)
        }
    }

    private fun checkLocked(ctx: Context, manual: Boolean): String {
        Prefs.putLong(ctx, PREF_LAST, System.currentTimeMillis())
        // Public repo: no token or password at all. A token is only an optional fallback for a private repo.
        var token = cleanToken(Prefs.getString(ctx, PREF_TOKEN))
        var c = open(UpdateCheck.LATEST_URL, token, "application/vnd.github+json")
        var code = c.responseCode
        if (code == 401 && token.isNotEmpty()) { // stale token: try without it (works if the repo is public)
            token = ""
            c = open(UpdateCheck.LATEST_URL, token, "application/vnd.github+json")
            code = c.responseCode
        }
        if (code == 403 || code == 429) return "GitHub is rate-limiting this network right now; it will try again later"
        if (code == 404) {
            // Tell apart "can't see the repo" (private) from "repo has no auto-installable release yet"
            val repoCode = open(UpdateCheck.REPO_URL, token, "application/vnd.github+json").responseCode
            return when {
                repoCode == 200 -> "Connected ✓. No auto-installable build yet: GitHub needs the AIRSCOPE_SIGNING_SEED secret, then one build."
                token.isEmpty() -> "Can't see the GitHub repo because it's private. Make it public (REPO SETTINGS) and updates need no password."
                else -> "The saved token can't see ${UpdateCheck.REPO}. Make the repo public instead (REPO SETTINGS)."
            }
        }
        if (code != 200) return "GitHub returned HTTP $code"
        val rel = UpdateCheck.parse(c.inputStream.bufferedReader().use { it.readText() }) ?: return "Couldn't read the latest release"
        val installed = installedBuild(ctx)
        if (rel.build <= installed) {
            return if (signingKind(ctx) == "stable") "Up to date (build $installed)"
            else "Connected ✓, but this install has a one-time key, so it can't auto-update. See the steps above."
        }

        val file = download(ctx, rel, token) ?: return "Build ${rel.build} found but download failed"
        val problem = verify(ctx, file, rel.build)
        if (problem != null) {
            Notifier.update(ctx, "AirScope update can't install", problem)
            return problem
        }
        if (!ctx.packageManager.canRequestPackageInstalls()) {
            val pi = PendingIntent.getActivity(
                ctx, 77,
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE,
            )
            Notifier.update(ctx, "AirScope build ${rel.build} is ready", "Tap to allow AirScope to install its own updates, then check again.", pi)
            return "Build ${rel.build} downloaded: allow \"Install unknown apps\" for AirScope"
        }
        Prefs.putLong(ctx, PREF_PENDING_BUILD, rel.build.toLong())
        if (!manual && (Engine.running || uiVisible)) {
            // K's rule (2026-12-22): a ready update is announced at once, and the app asks to be closed and reopened.
            // Installing kills the process, so it never happens under a running scan or an open screen by itself:
            // the notification's tap installs now; the in-app notice (onReady) stops the scan and installs.
            val pi = PendingIntent.getBroadcast(
                ctx, 78,
                Intent(ctx, UpdateReceiver::class.java).setAction(UpdateReceiver.ACTION_INSTALL)
                    .putExtra("path", file.absolutePath).putExtra("build", rel.build),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            Notifier.update(ctx, "New AirScope update: restart to install", readyText(rel.build, Engine.running) + " Tap here to install now.", pi)
            onReady?.invoke(rel.build)
            return "Build ${rel.build} ready: close and reopen AirScope to install it"
        }
        install(ctx, file, rel.build)
        return "Installing build ${rel.build}…"
    }

    /**
     * The in-app "close & install" button: installs the pending build right now (the scan has been stopped by the
     * caller). Blocking; returns null on success, else what went wrong.
     */
    fun installPendingNow(ctx: Context): String? {
        val app = ctx.applicationContext
        if (!busy.compareAndSet(false, true)) return "An update check is still running; try again in a moment"
        try {
            val build = pendingBuild(app)
            if (build <= 0) return "No update is waiting"
            if (!app.packageManager.canRequestPackageInstalls()) return "Allow \"Install unknown apps\" for AirScope first"
            val file = File(updatesDir(app), "AirScope-$build.apk")
            verify(app, file, build)?.let { return it }
            Prefs.putString(app, PREF_RESULT, "Installing build $build…")
            committedBuild = build
            install(app, file, build)
            return null
        } catch (e: Exception) {
            committedBuild = 0
            Prefs.putString(app, PREF_RESULT, "Update install failed: ${e.message}")
            return e.message ?: "unknown error"
        } finally {
            busy.set(false)
        }
    }

    /**
     * Installs an already-downloaded, verified update if nothing is in the way (not scanning, app not on screen).
     * Called when you leave the app and when scanning stops.
     */
    fun installPendingAsync(ctx: Context) {
        val app = ctx.applicationContext
        Thread {
            Thread.sleep(1500) // let a stopping scan finish first
            if (Engine.running || uiVisible || !busy.compareAndSet(false, true)) return@Thread
            try {
                val build = Prefs.getLong(app, PREF_PENDING_BUILD).toInt()
                if (build <= 0 || build == committedBuild || build <= installedBuild(app) || !app.packageManager.canRequestPackageInstalls()) return@Thread
                val file = File(updatesDir(app), "AirScope-$build.apk")
                if (!file.exists() || verify(app, file, build) != null) return@Thread
                Prefs.putString(app, PREF_RESULT, "Installing build $build…")
                committedBuild = build
                install(app, file, build)
            } catch (e: Exception) {
                committedBuild = 0
                Prefs.putString(app, PREF_RESULT, "Update install failed: ${e.message}")
            } finally {
                busy.set(false)
            }
        }.apply { isDaemon = true }.start()
    }

    fun updatesDir(ctx: Context) = File(ctx.filesDir, "updates").apply { mkdirs() }

    /** After an update: forget the pending build and delete downloaded files. */
    fun clearPending(ctx: Context) {
        Prefs.putLong(ctx, PREF_PENDING_BUILD, 0L)
        updatesDir(ctx).listFiles()?.forEach { it.delete() }
    }

    private fun open(url: String, token: String, accept: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 60_000
        c.instanceFollowRedirects = false
        c.setRequestProperty("Accept", accept)
        c.setRequestProperty("User-Agent", "AirScope-updater")
        c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
        if (token.isNotEmpty()) c.setRequestProperty("Authorization", "Bearer $token")
        return c
    }

    private fun download(ctx: Context, rel: UpdateCheck.Release, token: String): File? {
        val dir = updatesDir(ctx)
        val out = File(dir, "AirScope-${rel.build}.apk")
        dir.listFiles()?.forEach { if (it.name != out.name) it.delete() }
        if (out.exists() && verify(ctx, out, rel.build) == null) return out // already downloaded earlier
        val part = File(dir, out.name + ".part")
        var url = if (token.isNotEmpty()) rel.apiAssetUrl else rel.browserUrl
        url ?: return null
        var c = open(url, token, "application/octet-stream")
        var hops = 0
        while (c.responseCode in 301..308 && hops++ < 5) {
            url = c.getHeaderField("Location") ?: return null
            // The redirect goes to signed storage: never forward the GitHub token there.
            c = open(url, "", "application/octet-stream")
        }
        if (c.responseCode != 200) return null
        c.inputStream.use { inp -> part.outputStream().use { inp.copyTo(it) } }
        // Complete files only: a half-finished download is never mistaken for the update.
        if (!part.renameTo(out)) return null
        return out
    }

    @Suppress("DEPRECATION")
    private fun signers(info: PackageInfo?): List<String> {
        val si = info?.signingInfo ?: return emptyList()
        val sigs = if (si.hasMultipleSigners()) si.apkContentsSigners else si.signingCertificateHistory
        return sigs?.map { it.toCharsString() } ?: emptyList()
    }

    /** Same package, expected build, same signing key. Returns a problem description or null. */
    fun verify(ctx: Context, file: File, build: Int): String? {
        val pm = ctx.packageManager
        val archive = pm.getPackageArchiveInfo(file.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
            ?: return "Downloaded file isn't a valid APK"
        if (archive.packageName != ctx.packageName) return "Downloaded APK is a different app (${archive.packageName})"
        if (archive.longVersionCode < build) return "Release build number doesn't match the APK"
        val mine = signers(pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNING_CERTIFICATES))
        val theirs = signers(archive)
        if (theirs.isEmpty() || mine.isEmpty() || theirs.last() != mine.last()) {
            return "Connected ✓. Build $build is signed with a different key than the AirScope on this phone, so Android " +
                "won't update it in place. One time only: uninstall AirScope, then install build $build from GitHub Releases " +
                "(RELEASES button). Updates are automatic after that."
        }
        return null
    }

    fun install(ctx: Context, file: File, build: Int) {
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(ctx.packageName)
        if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                session.openWrite("base.apk", 0, file.length()).use { out ->
                    file.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                val status = Intent(ctx, UpdateReceiver::class.java).setAction(UpdateReceiver.ACTION_STATUS).putExtra("build", build)
                val pi = PendingIntent.getBroadcast(ctx, id, status, PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                session.commit(pi.intentSender)
            }
        } catch (e: Exception) {
            try { installer.abandonSession(id) } catch (_: Exception) { }
            throw e
        }
    }
}

/** Install results, "install now" taps, and the post-update notice. */
class UpdateReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_STATUS = "com.k.airscope.UPDATE_STATUS"
        const val ACTION_INSTALL = "com.k.airscope.UPDATE_INSTALL"
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        Notifier.ensureChannels(ctx)
        when (intent.action) {
            ACTION_INSTALL -> {
                val path = intent.getStringExtra("path") ?: return
                val build = intent.getIntExtra("build", 0)
                val pending = goAsync()
                Thread {
                    try {
                        val f = File(path)
                        val problem = if (!f.exists()) "The downloaded update is gone; it will download again." else Updater.verify(ctx, f, build)
                        if (problem != null) Notifier.update(ctx, "AirScope update didn't install", problem)
                        else Updater.install(ctx, f, build)
                    } catch (e: Exception) {
                        Notifier.update(ctx, "AirScope update failed", e.message ?: "unknown error")
                    }
                    pending.finish()
                }.start()
            }
            ACTION_STATUS -> {
                val build = intent.getIntExtra("build", 0)
                when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)) {
                    PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                        val confirm: Intent? = if (Build.VERSION.SDK_INT >= 33) {
                            intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                        } else {
                            @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_INTENT)
                        }
                        if (confirm != null) {
                            confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            val pi = PendingIntent.getActivity(ctx, 79, confirm, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                            Notifier.update(ctx, "Finish updating AirScope", "Tap to confirm installing build $build.", pi)
                        }
                    }
                    PackageInstaller.STATUS_SUCCESS -> Unit // MY_PACKAGE_REPLACED posts the notice
                    else -> Notifier.update(
                        ctx, "AirScope update didn't install",
                        intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "Unknown installer error",
                    )
                }
            }
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                Updater.clearPending(ctx)
                val b = try { Updater.installedBuild(ctx) } catch (_: Exception) { 0L }
                val resume = Prefs.getBool(ctx, "was_running", false)
                Notifier.update(
                    ctx, "AirScope updated to build $b",
                    if (resume) "Tap to reopen and resume scanning." else "Tap to open.",
                )
                Updater.schedule(ctx)
            }
            Intent.ACTION_BOOT_COMPLETED -> Updater.schedule(ctx)
        }
    }
}

/** Periodic background update check (every ~6 h when online). */
class UpdateJobService : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        Thread {
            try { Prefs.putString(this, Updater.PREF_RESULT, Updater.check(applicationContext, false)) } catch (_: Exception) { }
            jobFinished(params, false)
        }.start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = true
}
