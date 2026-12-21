package com.pocketnas

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONArray
import org.json.JSONObject
import java.util.LinkedList

/**
 * Lightweight NotificationListenerService that captures recent notifications
 * (WhatsApp, Instagram, YouTube, SMS, etc.) into a small in-memory buffer so
 * the client app can fetch them via GET /api/notifications.
 *
 * Requires the user to grant Notification Access once in Android Settings.
 */
class NotificationBridgeService : NotificationListenerService() {

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName) return
        if (sbn.isOngoing) return

        // Skip Android group summary placeholders (e.g. WhatsApp's "3 new messages" wrapper)
        if ((sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val extras = sbn.notification.extras ?: return
        val convTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.trim().orEmpty()
        val rawTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
        val rawText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()

        val title = if (convTitle.isNotEmpty()) convTitle else rawTitle
        val bodyText = if (bigText.isNotEmpty()) bigText else rawText
        val text = if (convTitle.isNotEmpty() && rawTitle.isNotEmpty() && rawTitle != convTitle && !bodyText.startsWith(rawTitle)) {
            "$rawTitle: $bodyText"
        } else {
            bodyText
        }
        if (title.isEmpty() && text.isEmpty()) return

        val appLabel = try {
            val ai = packageManager.getApplicationInfo(sbn.packageName, 0)
            packageManager.getApplicationLabel(ai).toString()
        } catch (_: Exception) {
            sbn.packageName
        }

        val entry = JSONObject().apply {
            put("id", "${sbn.key}_${sbn.postTime}")
            put("app", appLabel)
            put("pkg", sbn.packageName)
            put("title", title)
            put("text", text)
            put("time", sbn.postTime)
        }

        synchronized(buffer) {
            // Avoid duplicate re-posts of the exact same message within 2 seconds
            val dup = buffer.any {
                it.optString("pkg") == sbn.packageName &&
                    it.optString("title") == title &&
                    it.optString("text") == text &&
                    kotlin.math.abs(it.optLong("time") - sbn.postTime) < 2000L
            }
            if (dup) return
            buffer.addFirst(entry)
            while (buffer.size > MAX_ITEMS) {
                buffer.removeLast()
            }
        }
    }

    companion object {
        private const val MAX_ITEMS = 100
        private val buffer = LinkedList<JSONObject>()

        fun getNotificationsJson(): String {
            val arr = JSONArray()
            synchronized(buffer) {
                for (item in buffer) {
                    arr.put(item)
                }
            }
            return JSONObject().put("items", arr).toString()
        }

        fun clear() {
            synchronized(buffer) {
                buffer.clear()
            }
        }
    }
}
