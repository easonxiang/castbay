package com.weenas.castbay.service

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import com.weenas.castbay.BuildConfig
import com.weenas.castbay.util.Log
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Where installing an update has got to, for the About screen. */
sealed interface UpdateInstall {
    data object Idle : UpdateInstall
    /** [progress] 0..1, or null while the size isn't known. */
    data class Downloading(val progress: Float?) : UpdateInstall
    /** Android is installing the update or asking the person to confirm it. */
    data object Installing : UpdateInstall
    data class Failed(val reason: Reason) : UpdateInstall
    enum class Reason { DOWNLOAD, CHECKSUM, INSTALLER }
}

/**
 * Downloads an [AppUpdate]'s APK and installs it only when the person asks (About's Update
 * button). The APK must have the release's SHA-256 and belong to this package. Standard builds
 * use PackageInstaller sessions, which can update CastBay without another prompt on supported
 * Android versions; Android may still require confirmation. Session failures fall back to the
 * system APK installer. Builds without [BuildConfig.SELF_UPDATE] leave this out.
 */
class UpdateInstaller(context: Context) {
    private val appContext = context.applicationContext
    private val directory = File(appContext.cacheDir, "updates")

    /** Blocking; call off the main thread. Tries each of the update's addresses in turn. */
    fun download(update: AppUpdate, onProgress: (Float?) -> Unit): File {
        directory.mkdirs()
        // Only the one being fetched is kept.
        directory.listFiles()?.forEach { it.delete() }
        val file = File(directory, "CastBay-${update.version}.apk")
        var failure: Exception = IOException("no download address")
        for (url in update.apkUrls) {
            try {
                val sha256 = fetch(url, file, onProgress)
                if (update.sha256 != null && !sha256.equals(update.sha256, ignoreCase = true)) {
                    throw ChecksumException("SHA-256 $sha256, expected ${update.sha256}")
                }
                Log.i(TAG, "Downloaded ${update.version} from $url (${file.length()} bytes, SHA-256 $sha256)")
                return file
            } catch (error: Exception) {
                Log.w(TAG, "Download from $url failed: ${error.message}")
                file.delete()
                failure = error
            }
        }
        throw failure
    }

    /** Installs [apk] in a PackageInstaller session, falling back to Android's APK installer. */
    fun install(apk: File) {
        check(BuildConfig.SELF_UPDATE) { "In-app updates are disabled for this build" }
        val archivePackage = appContext.packageManager.getPackageArchiveInfo(apk.absolutePath, 0)?.packageName
        require(UpdateInstallPolicy.isOwnPackage(appContext.packageName, archivePackage)) {
            "Update APK is not this application"
        }

        val uri = FileProvider.getUriForFile(appContext, "${appContext.packageName}.updates", apk)
        try {
            installWithSession(apk, uri)
        } catch (error: Exception) {
            Log.w(TAG, "PackageInstaller session failed; opening the system installer: ${error.message}")
            openSystemInstaller(appContext, uri)
        }
    }

    private fun installWithSession(apk: File, uri: Uri) {
        val installer = appContext.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(appContext.packageName)
        params.setSize(apk.length())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }

        val sessionId = installer.createSession(params)
        try {
            installer.openSession(sessionId).use { session ->
                apk.inputStream().use { input ->
                    session.openWrite("CastBay.apk", 0, apk.length()).use { output ->
                        input.copyTo(output)
                        session.fsync(output)
                    }
                }
                val callback = Intent(appContext, UpdateInstallStatusReceiver::class.java)
                    .setAction("${appContext.packageName}.UPDATE_INSTALL_STATUS")
                    .putExtra(UpdateInstallStatusReceiver.EXTRA_APK_URI, uri.toString())
                val flags = PendingIntentFlags.forPackageInstaller()
                val statusIntent = android.app.PendingIntent.getBroadcast(
                    appContext,
                    sessionId,
                    callback,
                    flags
                )
                session.commit(statusIntent.intentSender)
            }
        } catch (error: Exception) {
            runCatching { installer.abandonSession(sessionId) }
            throw error
        }
        Log.i(TAG, "Committed PackageInstaller session $sessionId for ${appContext.packageName}")
    }

    companion object {
        internal fun openSystemInstaller(context: Context, uri: Uri) {
            val intent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }

        private const val TAG = "CastBayUpdate"
        private const val TIMEOUT_MS = 20_000
    }

    /** Saves [url] to [file], returning its SHA-256 (hex). */
    private fun fetch(url: String, file: File, onProgress: (Float?) -> Unit): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.instanceFollowRedirects = true
            if (connection.responseCode != HttpURLConnection.HTTP_OK) throw IOException("HTTP ${connection.responseCode}")
            val total = connection.getHeaderField("Content-Length")?.toLongOrNull()?.takeIf { it > 0 }
            val digest = MessageDigest.getInstance("SHA-256")
            var done = 0L
            var reported = -1
            connection.inputStream.use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                        done += n
                        val percent = total?.let { (done * 100 / it).toInt() } ?: -1
                        if (percent != reported) {
                            reported = percent
                            onProgress(total?.let { done.toFloat() / it })
                        }
                    }
                }
            }
            if (total != null && done != total) throw IOException("got $done of $total bytes")
            return digest.digest().joinToString("") { "%02x".format(it) }
        } finally {
            connection.disconnect()
        }
    }

    class ChecksumException(message: String) : IOException(message)
}

internal object UpdateInstallPolicy {
    fun isOwnPackage(currentPackage: String, archivePackage: String?): Boolean =
        archivePackage != null && archivePackage == currentPackage
}

private object PendingIntentFlags {
    fun forPackageInstaller(): Int = android.app.PendingIntent.FLAG_UPDATE_CURRENT or
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) android.app.PendingIntent.FLAG_MUTABLE else 0
}
