package app.postauto.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.core.content.IntentCompat
import app.postauto.PostautoApp
import app.postauto.core.Log
import app.postauto.data.UpdateFailure

/** PackageInstaller's answer to an update session (not exported; only our own PendingIntent reaches it). */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
        val updater = (context.applicationContext as? PostautoApp)?.updater
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                if (confirm == null) {
                    Log.w(TAG, "install needs confirmation, but no intent")
                    updater?.installResult(aborted = false, failure = UpdateFailure.INSTALL_FAILED, detail = "no confirmation intent")
                } else {
                    Log.i(TAG, "install waits for the user")
                    // Started by MainActivity once it is in the foreground (no background activity starts).
                    AndroidApkInstaller.requestConfirmation(confirm)
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                Log.i(TAG, "install succeeded")
                updater?.installResult(aborted = false, failure = null)
            }
            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                Log.i(TAG, "install cancelled by the user")
                updater?.installResult(aborted = true, failure = null)
            }
            else -> {
                Log.w(TAG, "install failed: status $status $message")
                updater?.installResult(aborted = false, failure = UpdateFailure.INSTALL_FAILED, detail = message)
            }
        }
    }

    private companion object {
        const val TAG = "update"
    }
}
