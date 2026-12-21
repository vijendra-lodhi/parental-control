package com.pocketnas

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import org.json.JSONArray
import org.json.JSONObject
import java.util.ArrayDeque

/** Only notification previews delivered by Android after the owner grants access. */
class NotificationBridgeService : NotificationListenerService() {
    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val n = sbn.notification
        if (sbn.packageName == packageName || sbn.isOngoing ||
            n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return

        val extras = n.extras ?: return
        val rawTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val conversation = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString().orEmpty()
        val app = runCatching {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString()
        }.getOrDefault(sbn.packageName)

        val style = runCatching { NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n) }.getOrNull()
        val messages = style?.messages.orEmpty().filter { !it.text.isNullOrBlank() }
        if (messages.isNotEmpty()) {
            // A single notification update can contain the entire recent conversation.
            val other = messages.lastOrNull { !it.person?.name.isNullOrBlank() }?.person?.name
            // Some senders supply a group title but omit isGroupConversation.
            val title = conversation.ifBlank { other?.toString() ?: rawTitle }
            val group = conversation.isNotBlank() && (style?.isGroupConversation == true ||
                conversation != other?.toString() && messages.any { it.person?.name != other })
            for (message in messages) {
                val sender = message.person?.name?.toString()
                val body = if (group && !sender.isNullOrBlank()) "$sender: " + message.text else message.text.toString()
                add(sbn, app, title, body, message.timestamp.takeIf { it > 0 } ?: sbn.postTime, true)
            }
            return
        }

        val text = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
            .ifBlank { extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty() }
        val title = conversation.ifBlank { rawTitle }
        if (title.isBlank() && text.isEmpty()) return
        val body = if (conversation.isNotBlank() && rawTitle.isNotBlank() && rawTitle != conversation &&
            !text.startsWith(rawTitle)) "$rawTitle: $text" else text
        add(sbn, app, title, body, sbn.postTime, false)
    }

    private fun add(sbn: StatusBarNotification, app: String, title: String, body: String, time: Long, structured: Boolean) {
        val chat = ChatTitle.resolve(sbn.packageName, title, body)
        val pkg = sbn.packageName
        synchronized(buffer) {
            if (structured && time <= clearedAt) return
            if (buffer.any {
                    it.optString("pkg") == pkg && it.optString("title") == chat &&
                        it.optString("text") == body &&
                        kotlin.math.abs(it.optLong("time") - time) < (if (structured) 1L else 2000L)
                }) return
            buffer.addFirst(JSONObject().apply {
                put("id", sbn.key + "_" + time + "_" + body.hashCode())
                put("app", app)
                put("pkg", pkg)
                put("title", chat)
                put("text", body)
                put("time", time)
            })
            if (buffer.size > MAX_ITEMS) buffer.removeLast()
        }
    }

    override fun onListenerDisconnected() {
        clear()
        super.onListenerDisconnected()
    }

    companion object {
        private const val MAX_ITEMS = 100
        private val buffer = ArrayDeque<JSONObject>()
        private var clearedAt = 0L

        fun getNotificationsJson(): String {
            val items = synchronized(buffer) { JSONArray(buffer) }
            return JSONObject().put("items", items).toString()
        }

        fun clear() {
            synchronized(buffer) {
                clearedAt = System.currentTimeMillis()
                buffer.clear()
            }
        }
    }
}
