package com.procam.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.Signature
import androidx.core.net.toUri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.annotation.StringRes
import androidx.core.content.edit
import com.procam.BuildConfig
import com.procam.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Where the updater is. */
sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val release: Release) : UpdateState
    /** Android must let ProCam install apps first ("Install unknown apps"). */
    data class NeedsPermission(val release: Release) : UpdateState
    data class Downloading(val release: Release, val progress: Float) : UpdateState
    data class Installing(val release: Release) : UpdateState
    data class Failed(@param:StringRes val message: Int, val detail: String? = null, val release: Release? = null) : UpdateState
}

/**
 * Updates from the project's GitHub releases. Checks the latest release; downloads its APK;
 * installs it only if its SHA-256 matches the one GitHub publishes and it is ProCam, newer, and
 * signed with the same key as the installed app. Android's installer does the rest.
 *
 * The only request: GitHub's public API for the latest release, with ProCam's version as the
 * User-Agent. Nothing about the person or the device is sent.
 */
class UpdateManager(context: Context) {

    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("procam_updates", Context.MODE_PRIVATE)

    val currentVersion: String = BuildConfig.VERSION_NAME

    val state: StateFlow<UpdateState> = shared.asStateFlow()

    var autoCheck: Boolean
        get() = prefs.getBoolean(KEY_AUTO, true)
        set(value) = prefs.edit { putBoolean(KEY_AUTO, value) }

    /** The version the person said "later" to: its sheet does not pop up again. */
    var dismissedVersion: String?
        get() = prefs.getString(KEY_DISMISSED, null)
        set(value) = prefs.edit { putString(KEY_DISMISSED, value) }

    /** Checks unless one ran in the last 12 hours (automatic) or always ([manual]). */
    suspend fun check(manual: Boolean) {
        val s = shared.value
        if (s is UpdateState.Checking || s is UpdateState.Downloading || s is UpdateState.Installing) return
        if (!manual) {
            if (!autoCheck) return
            if (System.currentTimeMillis() - prefs.getLong(KEY_LAST_CHECK, 0) < CHECK_INTERVAL_MS) return
        }
        shared.value = UpdateState.Checking
        val release = try {
            withContext(Dispatchers.IO) { fetchLatest() }
        } catch (e: Exception) {
            Log.w(TAG, "Update check failed", e)
            // A silent automatic check leaves no error behind; a manual one says what happened.
            shared.value = if (manual) UpdateState.Failed(R.string.update_unreachable, e.message) else UpdateState.Idle
            return
        }
        prefs.edit { putLong(KEY_LAST_CHECK, System.currentTimeMillis()) }
        shared.value = if (release != null && Versions.isNewer(release.version, currentVersion)) {
            UpdateState.Available(release)
        } else {
            UpdateState.UpToDate
        }
    }

    /**
     * Downloads, verifies and hands the release to Android's installer. Asks for the "Install
     * unknown apps" permission first when ProCam does not have it yet.
     */
    suspend fun install(release: Release) {
        if (!app.packageManager.canRequestPackageInstalls()) {
            shared.value = UpdateState.NeedsPermission(release)
            return
        }
        try {
            val apk = withContext(Dispatchers.IO) { download(release) }
            withContext(Dispatchers.IO) { verify(apk, release) }
            shared.value = UpdateState.Installing(release)
            withContext(Dispatchers.IO) { commit(apk) }
        } catch (e: VerificationException) {
            Log.w(TAG, "Update refused", e)
            shared.value = UpdateState.Failed(e.reason, e.message, release)
        } catch (e: Exception) {
            Log.w(TAG, "Update failed", e)
            shared.value = UpdateState.Failed(R.string.update_failed, e.message, release)
        }
    }

    /** The system page where the person lets ProCam install apps. */
    fun permissionIntent(): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${app.packageName}".toUri())

    /** Back from that page: carries on if the permission was given. */
    suspend fun onResumed() {
        val s = shared.value
        if (s is UpdateState.NeedsPermission && app.packageManager.canRequestPackageInstalls()) install(s.release)
    }

    fun later(release: Release) {
        dismissedVersion = release.version
    }

    // region network

    private fun fetchLatest(): Release? {
        val c = open("https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases/latest")
        c.setRequestProperty("Accept", "application/vnd.github+json")
        c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
        try {
            return when (c.responseCode) {
                200 -> ReleaseParser.parse(c.inputStream.bufferedReader().use { it.readText() })
                // ProCam has releases: "not found" means the repository is not public (or moved),
                // which must not read as "up to date".
                else -> throw IOException("GitHub answered ${c.responseCode}")
            }
        } finally {
            c.disconnect()
        }
    }

    private suspend fun download(release: Release): File {
        val dir = File(app.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val file = File(dir, "ProCam-${release.version}.apk")
        val c = open(release.apkUrl)
        try {
            if (c.responseCode != 200) throw IOException("Download answered ${c.responseCode}")
            val total = c.contentLengthLong.takeIf { it > 0 } ?: release.apkSize
            var done = 0L
            var lastShown = -1
            shared.value = UpdateState.Downloading(release, 0f)
            c.inputStream.use { input ->
                file.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        val pct = if (total > 0) (done * 100 / total).toInt() else 0
                        if (pct != lastShown) {
                            lastShown = pct
                            shared.value = UpdateState.Downloading(release, pct / 100f)
                        }
                    }
                }
            }
        } finally {
            c.disconnect()
        }
        return file
    }

    private fun open(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "ProCam/$currentVersion (Android)")
        }

    // endregion

    // region verification and install

    private class VerificationException(@param:StringRes val reason: Int, message: String) : Exception(message)

    private fun verify(apk: File, release: Release) {
        if (release.apkSize > 0 && apk.length() != release.apkSize) {
            throw VerificationException(R.string.update_failed_integrity, "Size ${apk.length()} != ${release.apkSize}")
        }
        release.sha256?.let { expected ->
            val actual = sha256(apk)
            if (actual != expected) throw VerificationException(R.string.update_failed_integrity, "SHA-256 $actual != $expected")
        }
        val pm = app.packageManager
        val archive = pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNING_CERTIFICATES)
            ?: throw VerificationException(R.string.update_failed_integrity, "Not an APK")
        if (archive.packageName != app.packageName) {
            throw VerificationException(R.string.update_failed_signature, "Package ${archive.packageName}")
        }
        val installed = pm.getPackageInfo(app.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        if (archive.longVersionCode <= installed.longVersionCode) {
            throw VerificationException(R.string.update_failed_integrity, "Version code ${archive.longVersionCode} is not newer")
        }
        if (!sameSigners(signers(archive.signingInfo), signers(installed.signingInfo))) {
            throw VerificationException(R.string.update_failed_signature, "Signing certificate differs")
        }
    }

    private fun signers(info: android.content.pm.SigningInfo?): Set<String> {
        info ?: return emptySet()
        val sigs: Array<Signature> = if (info.hasMultipleSigners()) info.apkContentsSigners else info.signingCertificateHistory
        return sigs.map { sha256(it.toByteArray()) }.toSet()
    }

    private fun sameSigners(a: Set<String>, b: Set<String>) = a.isNotEmpty() && a.intersect(b).isNotEmpty()

    private fun commit(apk: File) {
        val installer = app.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(app.packageName)
            setSize(apk.length())
            // An update of itself: Android may skip the confirmation once ProCam installed it.
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("ProCam.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val intent = Intent(app, UpdateInstallReceiver::class.java)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            session.commit(PendingIntent.getBroadcast(app, id, intent, flags).intentSender)
        }
    }

    // endregion

    companion object {
        private const val TAG = "ProCamUpdate"
        private const val KEY_AUTO = "auto"
        private const val KEY_LAST_CHECK = "lastCheck"
        private const val KEY_DISMISSED = "dismissed"
        private const val CHECK_INTERVAL_MS = 12 * 60 * 60 * 1000L

        /** One state for the whole process: the install result arrives through a receiver. */
        private val shared = MutableStateFlow<UpdateState>(UpdateState.Idle)

        internal fun reportInstallFailure(detail: String?, aborted: Boolean) {
            val release = when (val s = shared.value) {
                is UpdateState.Installing -> s.release
                is UpdateState.Downloading -> s.release
                else -> null
            }
            // Cancelled in Android's dialog: the update is simply still available.
            shared.value = if (aborted && release != null) UpdateState.Available(release)
            else UpdateState.Failed(R.string.update_failed, detail, release)
        }

        fun sha256(file: File): String = file.inputStream().use { input ->
            val md = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
            md.digest().joinToString("") { "%02x".format(it) }
        }

        fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}

/** Android's installer reports here: shows its confirmation when needed, or the failure. */
class UpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)?.let { runCatching { context.startActivity(it) } }
            }
            PackageInstaller.STATUS_SUCCESS -> Unit // Android restarts ProCam on the new version.
            else -> UpdateManager.reportInstallFailure(
                intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "status $status",
                aborted = status == PackageInstaller.STATUS_FAILURE_ABORTED,
            )
        }
    }
}
