package com.weenas.castbay.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import com.weenas.castbay.util.Log

/** Handles PackageInstaller results and opens the regular installer when a session cannot finish. */
class UpdateInstallStatusReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val statusMessage = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
        when (status) {
            PackageInstaller.STATUS_SUCCESS -> Log.i(TAG, "PackageInstaller update completed")
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirmation = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                if (confirmation != null) {
                    Log.i(TAG, "PackageInstaller requires user confirmation")
                    confirmation.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(confirmation)
                } else {
                    fallback(context, intent, "confirmation intent missing")
                }
            }
            else -> fallback(context, intent, "status=$status $statusMessage")
        }
    }

    private fun fallback(context: Context, intent: Intent, reason: String) {
        val rawUri = intent.getStringExtra(EXTRA_APK_URI)
        val uri = rawUri?.let { runCatching { Uri.parse(it) }.getOrNull() }
        if (uri == null) {
            Log.e(TAG, "PackageInstaller failed and no APK is available for fallback: $reason")
            return
        }
        Log.w(TAG, "PackageInstaller failed; opening the system installer: $reason")
        runCatching { UpdateInstaller.openSystemInstaller(context, uri) }
            .onFailure { Log.e(TAG, "Could not open the system installer", it) }
    }

    companion object {
        const val EXTRA_APK_URI = "com.weenas.castbay.extra.UPDATE_APK_URI"
        private const val TAG = "CastBayUpdate"
    }
}
