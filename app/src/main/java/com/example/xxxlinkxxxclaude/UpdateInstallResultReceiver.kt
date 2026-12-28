package com.example.p2pcodec2

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.util.Log
import android.widget.Toast

internal class UpdateInstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status != PackageInstaller.STATUS_PENDING_USER_ACTION) {
            if (status != PackageInstaller.STATUS_SUCCESS) {
                val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
                Log.w(TAG, "Package installer failed: $message")
                Toast.makeText(context, "Update installation failed", Toast.LENGTH_LONG).show()
            }
            return
        }
        try {
            @Suppress("DEPRECATION")
            val confirmation = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                ?: error("Package installer did not provide confirmation intent")
            context.startActivity(confirmation.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (error: Exception) {
            Log.w(TAG, "Unable to open package installer confirmation", error)
            Toast.makeText(context, "Could not open the installer", Toast.LENGTH_LONG).show()
        }
    }

    private companion object {
        const val TAG = "XLinkUpdater"
    }
}
