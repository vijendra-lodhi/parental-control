package com.pocketnas

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat

class ServerService : Service() {

    private var server: TinyHttpServer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var responder: LanResponder? = null
    private var nsdManager: NsdManager? = null
    private var registrationListener: NsdManager.RegistrationListener? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            getSharedPreferences(MainActivity.PREFS_NAME, MODE_PRIVATE).edit().putBoolean("server_enabled", false).apply()
            stopSelf()
            return START_NOT_STICKY
        }

        if (!shouldRun(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        val notification = buildNotification(if (listening) "Listening on port $PORT" else "Connecting on port $PORT…")
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)

        runCatching { acquireLocks() }.onFailure { android.util.Log.w("PocketNAS", "Lock unavailable", it) }
        if (server == null) {
            active = this
            server = TinyHttpServer(applicationContext, PORT) { ready ->
                mainExecutor.execute {
                    if (active !== this) return@execute
                    listening = ready
                    if (ready) registerNsd() else unregisterNsd()
                    val message = if (ready) "Listening on port $PORT" else "Port $PORT unavailable · retrying"
                    getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(message))
                }
            }.also { it.start() }
        }
        isRunning = true

        // START_STICKY asks Android to restart the service if it ever gets evicted under memory pressure.
        return START_STICKY
    }

    override fun onDestroy() {
        active = null
        listening = false
        isRunning = false
        unregisterNsd()
        server?.stop()
        server = null
        releaseLocks()
        super.onDestroy()
    }

    private fun registerNsd() {
        if (registrationListener != null) return
        val deviceLabel = discoveryName(this)
        if (responder == null) responder = LanResponder(deviceLabel).also { it.start() }
        runCatching {
            val info = NsdServiceInfo().apply {
                serviceName = "PocketNAS - $deviceLabel"
                serviceType = "_pocketnas._tcp."
                port = PORT
            }
            val listener = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {}
                override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    if (registrationListener === this) registrationListener = null
                }
                override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {}
                override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
            }
            nsdManager = (getSystemService(Context.NSD_SERVICE) as NsdManager).also {
                it.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
            }
            registrationListener = listener
        }
    }

    private fun unregisterNsd() {
        responder?.close()
        responder = null
        val listener = registrationListener ?: return
        registrationListener = null
        runCatching { nsdManager?.unregisterService(listener) }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun acquireLocks() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (wakeLock == null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PocketNAS::ServerWakeLock")
                .apply { acquire() }
        }
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        if (wifiLock == null) {
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm.createWifiLock(mode, "PocketNAS::WifiLock")
                .apply { acquire() }
        }
    }

    private fun releaseLocks() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        wifiLock?.let { if (it.isHeld) it.release() }
        wifiLock = null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "PocketNAS Server",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps your home media and backup server running 24/7"
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("PocketNAS")
            .setOnlyAlertOnce(true)
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_menu_view, "Show app", openIntent)
            .addAction(android.R.drawable.ic_media_pause, "Stop server", PendingIntent.getService(
                this, 1, Intent(this, ServerService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
            ))
            .setOngoing(true)
            .build()
    }

    companion object {
        const val PORT = 8080
        const val ACTION_STOP = "com.pocketnas.STOP"
        private const val CHANNEL_ID = "pocketnas_server"
        private const val NOTIFICATION_ID = 1001

        @Volatile
        var isRunning: Boolean = false
            private set

        private var active: ServerService? = null
        var listening = false
            private set

        const val NAME_KEY = "discovery_name"

        fun discoveryName(context: Context): String =
            context.getSharedPreferences(MainActivity.PREFS_NAME, MODE_PRIVATE)
                .getString(NAME_KEY, null) ?: Build.MODEL.takeIf { it.toByteArray().size <= 44 } ?: "PocketNAS"

        fun rename(context: Context, name: String) {
            if (name == discoveryName(context)) return
            context.getSharedPreferences(MainActivity.PREFS_NAME, MODE_PRIVATE).edit().putString(NAME_KEY, name).apply()
            active?.takeIf { listening }?.apply {
                unregisterNsd()
                registerNsd()
            }
        }

        fun credentialsChanged() { active?.server?.invalidateSessions() }

        fun shouldRun(context: Context): Boolean {
            val prefs = context.getSharedPreferences(MainActivity.PREFS_NAME, MODE_PRIVATE)
            val password = prefs.getString(MainActivity.KEY_FAMILY_PIN, null)
            return prefs.getBoolean("server_enabled", prefs.contains(MainActivity.KEY_FAMILY_PIN)) &&
                !password.isNullOrBlank() && password != "1234"
        }

        fun start(context: Context) {
            val intent = Intent(context, ServerService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.getSharedPreferences(MainActivity.PREFS_NAME, MODE_PRIVATE)
                .edit().putBoolean("server_enabled", false).apply()
            context.stopService(Intent(context, ServerService::class.java))
        }
    }
}
