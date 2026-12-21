package com.pl8maker.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import com.pl8maker.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** A newer build found on the GitHub Releases page. */
data class UpdateInfo(val build: Int, val notes: String, val apkUrl: String, val sizeBytes: Long)

/**
 * Checks GitHub Releases for a newer build of PL8 maker and installs it.
 *
 * Every build CI publishes is named `PL8-maker-b<build>-<commit>.apk`; the app
 * compares that build number with its own version code. The new APK is signed
 * with the same key, so Android installs it over the current app and keeps the
 * user's projects and samples.
 */
object Updater {
    private const val TAG = "PL8Update"
    private val apkName = Regex("""PL8-maker-b(\d+)-[0-9a-f]+\.apk""")
    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    private data class Release(val body: String? = null, val assets: List<Asset> = emptyList())

    @Serializable
    private data class Asset(
        val name: String,
        val size: Long = 0,
        @SerialName("browser_download_url") val url: String,
    )

    val currentBuild: Int get() = BuildConfig.VERSION_CODE

    /** Returns the newer build, or null if this one is the newest. Throws on network errors. */
    suspend fun check(): UpdateInfo? = withContext(Dispatchers.IO) {
        val api = "https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases/tags/${BuildConfig.UPDATE_TAG}"
        val text = get(api).use { it.inputStream.bufferedReader().readText() }
        parse(text, currentBuild)
    }

    /** Reads GitHub's release JSON; returns its APK if it's newer than [current]. */
    internal fun parse(releaseJson: String, current: Int): UpdateInfo? {
        val release = json.decodeFromString<Release>(releaseJson)
        val newest = release.assets.mapNotNull { a ->
            apkName.matchEntire(a.name)?.groupValues?.get(1)?.toIntOrNull()?.let { it to a }
        }.maxByOrNull { it.first } ?: return null
        if (newest.first <= current) return null
        return UpdateInfo(newest.first, cleanNotes(release.body), newest.second.url, newest.second.size)
    }

    /** The first line of the release notes: the change that made this build. */
    private fun cleanNotes(body: String?): String =
        body?.lineSequence()?.firstOrNull()?.substringAfter(": ", "")?.trim().orEmpty()

    /** Android must allow PL8 maker to install apps before it can update itself. */
    fun canInstall(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

    fun openInstallPermissionSettings(context: Context) {
        context.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    /** Downloads the APK into the app's cache, reporting progress from 0 to 1. */
    suspend fun download(context: Context, info: UpdateInfo, onProgress: (Float) -> Unit): File =
        withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, "updates").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            val file = File(dir, "PL8-maker-b${info.build}.apk")
            get(info.apkUrl).use { conn ->
                val total = conn.contentLengthLong.takeIf { it > 0 } ?: info.sizeBytes
                conn.inputStream.use { input ->
                    file.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        var done = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            if (total > 0) onProgress((done.toFloat() / total).coerceIn(0f, 1f))
                        }
                    }
                }
            }
            if (info.sizeBytes > 0 && file.length() != info.sizeBytes) {
                file.delete()
                throw IOException("The download was incomplete")
            }
            file
        }

    /**
     * Hands the APK to Android's package installer. Android then shows its own
     * "Update this app?" screen; PL8 maker closes and restarts when it's done.
     */
    suspend fun install(context: Context, apk: File) = withContext(Dispatchers.IO) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("base.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val intent = Intent(context, InstallResultReceiver::class.java)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
            session.commit(PendingIntent.getBroadcast(context, id, intent, flags).intentSender)
        }
    }

    private fun get(url: String): HttpURLConnection {
        var conn = URL(url).openConnection() as HttpURLConnection
        // GitHub sends downloads through a redirect to its file servers.
        repeat(5) {
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("Accept", if (url.contains("api.github.com")) "application/vnd.github+json" else "application/octet-stream")
            conn.setRequestProperty("User-Agent", "PL8-maker/${BuildConfig.VERSION_NAME}")
            val code = conn.responseCode
            if (code in 300..399) {
                val next = conn.getHeaderField("Location") ?: throw IOException("Bad redirect")
                conn.disconnect()
                conn = URL(URL(conn.url, next).toString()).openConnection() as HttpURLConnection
                return@repeat
            }
            if (code == 404) throw IOException("No builds published yet")
            if (code != 200) throw IOException("GitHub answered $code")
            return conn
        }
        throw IOException("Too many redirects")
    }

    internal fun log(msg: String) = Log.i(TAG, msg)
}

private fun <T> HttpURLConnection.use(block: (HttpURLConnection) -> T): T = try { block(this) } finally { disconnect() }

/** Receives the installer's answer: asks the user to confirm, or reports a failure. */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else intent.getParcelableExtra(Intent.EXTRA_INTENT)
                confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)?.let(context::startActivity)
            }
            PackageInstaller.STATUS_SUCCESS -> Updater.log("Update installed")
            else -> {
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "status $status"
                Updater.log("Update failed: $msg")
                UpdateState.failure = msg
            }
        }
    }
}

/** Lets the receiver report an install failure back to the screen. */
object UpdateState {
    @Volatile var failure: String? = null
}
