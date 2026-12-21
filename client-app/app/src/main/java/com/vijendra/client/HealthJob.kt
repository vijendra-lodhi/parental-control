package com.vijendra.client

import android.app.*
import android.app.job.*
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.Future

// Opt-in. Only checks for a public readiness response. No credentials or file data.
class HealthJob : JobService() {
    private val worker = Executors.newSingleThreadExecutor()
    private var pending: Future<*>? = null
    private var current: JobParameters? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val prefs = getSharedPreferences("server", MODE_PRIVATE)
        val base = prefs.getString("url", null) ?: return false
        current = params
        pending = worker.submit {
            val ok = runCatching {
                val url = URL("$base/api/health")
                val conn = (params.network?.openConnection(url) ?: url.openConnection()) as? HttpURLConnection
                    ?: return@runCatching false
                try {
                    conn.connectTimeout = 5000
                    conn.readTimeout = 5000
                    conn.instanceFollowRedirects = false
                    conn.useCaches = false
                    conn.inputStream.use { stream ->
                        val buffer = ByteArray(256)
                        var total = 0
                        while (total < buffer.size) {
                            val read = stream.read(buffer, total, buffer.size - total)
                            if (read <= 0) break
                            total += read
                        }
                        val result = JSONObject(String(buffer, 0, total, Charsets.UTF_8))
                        result.optString("service") == "PocketNAS" && result.optBoolean("ready")
                    }
                } finally { conn.disconnect() }
            }.getOrDefault(false)
            mainExecutor.execute {
                if (current !== params) return@execute
                if (prefs.getBoolean("monitor", false) && prefs.getString("url", "") == base) {
                    val missing = if (ok) 0 else prefs.getInt("misses", 0) + 1
                    prefs.edit().putInt("misses", missing).apply()
                    if (ok) getSystemService(NotificationManager::class.java).cancel(ID)
                    if (missing == 2) alert()
                }
                current = null
                jobFinished(params, false)
            }
        }
        return true
    }

    private fun alert() {
        val manager = getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return
        manager.createNotificationChannel(NotificationChannel("health", "Server availability", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val message = "Two checks failed. Check Wi-Fi/internet, the server address and whether the phone needs unlocking."
        manager.notify(ID, Notification.Builder(this, "health")
            .setContentTitle("PocketNAS unreachable").setContentText(message)
            .setStyle(Notification.BigTextStyle().bigText(message))
            .setSmallIcon(android.R.drawable.stat_notify_error).setAutoCancel(true).setContentIntent(open).build())
    }

    override fun onStopJob(params: JobParameters): Boolean {
        current = null
        pending?.cancel(true)
        return false
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    companion object {
        private const val ID = 510
        private fun isPrivateLanUrl(url: String): Boolean {
            val host = runCatching { URL(url).host }.getOrNull().orEmpty()
            val octets = host.split('.').map { it.toIntOrNull() ?: -1 }
            if (octets.size != 4 || !octets.all { it in 0..255 }) return false
            return host.startsWith("192.168.") || host.startsWith("10.") ||
                (host.startsWith("172.") && octets[1] in 16..31) || host == "127.0.0.1"
        }

        fun configure(context: Context, enabled: Boolean) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            context.getSystemService(NotificationManager::class.java).cancel(ID)
            if (!enabled) { scheduler.cancel(ID); return }
            val savedUrl = context.getSharedPreferences("server", Context.MODE_PRIVATE).getString("url", "").orEmpty()
            val request = if (savedUrl.isEmpty() || isPrivateLanUrl(savedUrl)) {
                NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
            } else {
                NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
            }
            scheduler.schedule(JobInfo.Builder(ID, ComponentName(context, HealthJob::class.java))
                .setRequiredNetwork(request).setPeriodic(15 * 60_000L).setPersisted(true).build())
        }
    }
}
