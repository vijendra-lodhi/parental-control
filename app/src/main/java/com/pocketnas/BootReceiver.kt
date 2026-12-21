package com.pocketnas

import android.app.ForegroundServiceStartNotAllowedException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log

// BOOT_COMPLETED arrives after credential-protected storage becomes available.
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            val prefs = context.getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
            if (ServerService.shouldRun(context) && prefs.getBoolean(MainActivity.KEY_AUTO_START, true)) {
                try {
                    ServerService.start(context)
                } catch (e: Exception) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        e is ForegroundServiceStartNotAllowedException
                    ) {
                        Log.w("PocketNAS", "Boot FGS blocked; ensure battery exemption is enabled", e)
                    } else {
                        Log.e("PocketNAS", "Failed to auto-start on boot", e)
                    }
                }
            }
        }
    }
}
