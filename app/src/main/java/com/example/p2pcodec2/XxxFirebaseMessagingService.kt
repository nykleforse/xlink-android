package com.example.p2pcodec2

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.xxxlinkxxx.R
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import java.security.MessageDigest
import java.security.SecureRandom
import kotlin.math.absoluteValue
import org.json.JSONException
import org.json.JSONObject

class XxxFirebaseMessagingService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        super.onNewToken(token)
        sendBroadcast(Intent(ACTION_TOKEN_REFRESHED).setPackage(packageName))
    }

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        // A PIN panic wipe leaves an encrypted recovery file but deliberately
        // disables all account activity until the owner restores photo+password.
        if (securePrefsOrNull()?.getBoolean(KEY_PIN_RECOVERY_PENDING, false) == true) {
            cancelCallNotification()
            return
        }
        createNotificationChannels()
        when (message.data["type"]) {
            "call" -> showCallNotification(message.data)
            "call_cancel" -> cancelCallNotification()
            "message" -> showMessageNotification(message.data)
            else -> showFallbackNotification(message)
        }
    }

    private fun cancelCallNotification() {
        notificationManager().cancel(NOTIFICATION_CALL_ID)
    }

    private fun showCallNotification(data: Map<String, String>) {
        // Suppress FCM-driven call notif when app is in foreground — the Firestore
        // listener already shows the in-app incoming-call screen with its own
        // ringtone. Double-firing causes two overlapping sounds.
        if (NotificationForegroundState.isForeground()) return
        val callerId = data["callerId"].orEmpty()
        val callerName = contactName(callerId)
        val intent = contentIntent()
        val notification = NotificationCompat.Builder(this, NOTIFICATION_CALLS_CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Incoming call")
            .setContentText(callerName.ifBlank { "Unknown caller" })
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setDefaults(NotificationCompat.DEFAULT_VIBRATE)
            .setSound(notificationSound(R.raw.incoming_call))
            .setVibrate(longArrayOf(0L, 250L, 150L, 250L, 150L, 500L))
            .setBadgeIconType(NotificationCompat.BADGE_ICON_SMALL)
            .setNumber(1)
            .setContentIntent(intent)
            .setFullScreenIntent(intent, true)
            .setAutoCancel(true)
            .setOngoing(true)
            .build()
        notificationManager().notify(NOTIFICATION_CALL_ID, notification)
    }

    private fun showMessageNotification(data: Map<String, String>) {
        val messageId = data["messageId"].orEmpty()
        val traceId = pushTraceId(messageId)
        if (traceId != null) Log.d(LOG_TAG, "Push received messageId=$traceId")
        if (NotificationForegroundState.isForeground()) return

        val prefs by lazy(LazyThreadSafetyMode.NONE) { securePrefsOrNull() }
        val posted = messageDeduplicator.postIfNew(
            key = messageNotificationKey(data["notificationEventId"], messageId),
            elapsedMillis = SystemClock.elapsedRealtime(),
            wallMillis = System.currentTimeMillis(),
            readEncrypted = { readNotificationHistory(prefs) },
            writeEncrypted = { writeNotificationHistory(prefs, it) },
            post = { postMessageNotification(data, messageId) }
        )
        if (!posted && traceId != null) Log.d(LOG_TAG, "Push duplicate messageId=$traceId")
    }

    private fun postMessageNotification(data: Map<String, String>, messageId: String) {
        val senderId = data["senderId"].orEmpty()
        val groupId = data["groupId"].orEmpty()
        val openChatId = notificationChatId(senderId, groupId)
        val senderName = contactName(senderId).ifBlank { "New message" }
        val body = data["body"]?.takeIf { it.isNotBlank() } ?: "Encrypted message"
        val count = incrementUnreadCount()
        val notification = NotificationCompat.Builder(this, NOTIFICATION_MESSAGES_CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(senderName)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setDefaults(NotificationCompat.DEFAULT_VIBRATE)
            .setSound(notificationSound(R.raw.incoming_message))
            .setBadgeIconType(NotificationCompat.BADGE_ICON_SMALL)
            .setNumber(count)
            .setContentIntent(contentIntent(openChatId, messageId))
            .setAutoCancel(true)
            .build()
        notificationManager().notify((NOTIFICATION_MESSAGE_ID_BASE + openChatId.hashCode()).absoluteValue, notification)
    }

    private fun readNotificationHistory(prefs: SharedPreferences?): Map<String, Long>? {
        if (prefs == null) return null
        return try {
            val encoded = prefs.getString(KEY_MESSAGE_NOTIFICATION_DEDUPE, null)
            if (encoded.isNullOrBlank()) emptyMap() else {
                val json = JSONObject(encoded)
                json.keys().asSequence().associateWith { json.optLong(it, 0L) }
            }
        } catch (_: JSONException) {
            emptyMap()
        } catch (_: Exception) {
            null
        }
    }

    private fun writeNotificationHistory(prefs: SharedPreferences?, entries: Map<String, Long>): Boolean =
        try {
            prefs?.edit()
                ?.putString(KEY_MESSAGE_NOTIFICATION_DEDUPE, JSONObject(entries).toString())
                ?.commit() == true
        } catch (_: Exception) {
            false
        }

    private fun pushTraceId(messageId: String): String? {
        if (!Log.isLoggable(LOG_TAG, Log.DEBUG)) return null
        if (messageId.isBlank()) return "missing"
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(pushTraceSalt)
        return digest.digest(messageId.toByteArray(Charsets.UTF_8))
            .take(8).joinToString("") { "%02x".format(it) }
    }

    private fun showFallbackNotification(message: RemoteMessage) {
        val title = message.notification?.title ?: "XxxLink"
        val body = message.notification?.body ?: "New activity"
        val count = incrementUnreadCount()
        val notification = NotificationCompat.Builder(this, NOTIFICATION_MESSAGES_CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setDefaults(NotificationCompat.DEFAULT_VIBRATE)
            .setSound(notificationSound(R.raw.incoming_message))
            .setBadgeIconType(NotificationCompat.BADGE_ICON_SMALL)
            .setNumber(count)
            .setContentIntent(contentIntent())
            .setAutoCancel(true)
            .build()
        notificationManager().notify(NOTIFICATION_FALLBACK_ID, notification)
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        // Clean up dead v3 channels (cached broken sound URIs).
        runCatching {
            notificationManager().deleteNotificationChannel(LEGACY_CALLS_CHANNEL_ID)
            notificationManager().deleteNotificationChannel(LEGACY_MESSAGES_CHANNEL_ID)
        }
        val callSound = notificationSound(R.raw.incoming_call)
        val messageSound = notificationSound(R.raw.incoming_message)
        val callAudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val messageAudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val callsChannel = NotificationChannel(
            NOTIFICATION_CALLS_CHANNEL_ID,
            "Calls",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Incoming call alerts"
            enableVibration(true)
            setSound(callSound, callAudioAttributes)
            setShowBadge(true)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        val messagesChannel = NotificationChannel(
            NOTIFICATION_MESSAGES_CHANNEL_ID,
            "Messages",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Incoming message alerts"
            enableVibration(true)
            setSound(messageSound, messageAudioAttributes)
            setShowBadge(true)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        notificationManager().createNotificationChannels(listOf(callsChannel, messagesChannel))
    }

    private fun notificationSound(resId: Int): Uri =
        Uri.parse("android.resource://$packageName/$resId")

    private fun contentIntent(openChatId: String? = null, messageId: String? = null): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (!openChatId.isNullOrBlank()) putExtra("openChatId", openChatId)
            if (!messageId.isNullOrBlank()) putExtra("messageId", messageId)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
        // Use openChatId as requestCode discriminator so multiple per-sender
        // PendingIntents stay independent (otherwise FLAG_UPDATE_CURRENT
        // overrides all to the latest sender).
        val requestCode = "$openChatId|$messageId".hashCode()
        return PendingIntent.getActivity(this, requestCode, intent, flags)
    }

    private fun contactName(id: String): String {
        if (id.isBlank()) return ""
        val prefs = securePrefsOrNull() ?: return id
        return prefs.getString("$KEY_CONTACT_PREFIX$id", null)?.takeIf { it.isNotBlank() } ?: id
    }

    private fun incrementUnreadCount(): Int {
        // Safe display fallback; never persist count through plaintext storage.
        val prefs = securePrefsOrNull() ?: return 1
        val count = prefs.getInt(KEY_UNREAD_NOTIFICATION_COUNT, 0) + 1
        prefs.edit().putInt(KEY_UNREAD_NOTIFICATION_COUNT, count).apply()
        return count
    }

    private fun securePrefsOrNull(): SharedPreferences? =
        when (val result = SecurePrefs.open(this)) {
            is SecurePrefsResult.Open -> result.prefs
            is SecurePrefsResult.Unavailable -> null
        }

    private fun notificationManager(): NotificationManager =
        getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    companion object {
        private const val KEY_PIN_RECOVERY_PENDING = "pin_recovery_pending"
        internal const val ACTION_TOKEN_REFRESHED = "com.example.xxxlinkxxx.action.FCM_TOKEN_REFRESHED"
        private const val KEY_CONTACT_PREFIX = "contact_name_"
        private const val KEY_UNREAD_NOTIFICATION_COUNT = "unread_notification_count"
        private const val KEY_MESSAGE_NOTIFICATION_DEDUPE = "message_notification_dedupe_v1"
        private const val LOG_TAG = "XLinkPush"
        private val messageDeduplicator = MessageNotificationDeduplicator()
        private val pushTraceSalt by lazy { ByteArray(32).also(SecureRandom()::nextBytes) }
        // v4: see MainActivity for rationale (raw resource rename invalidated
        // the cached sound URI on v3 channels).
        private const val NOTIFICATION_CALLS_CHANNEL_ID = "xxxlink_calls_v4"
        private const val NOTIFICATION_MESSAGES_CHANNEL_ID = "xxxlink_messages_v4"
        private const val LEGACY_CALLS_CHANNEL_ID = "xxxlink_calls_v3"
        private const val LEGACY_MESSAGES_CHANNEL_ID = "xxxlink_messages_v3"
        private const val NOTIFICATION_CALL_ID = 5001
        private const val NOTIFICATION_MESSAGE_ID_BASE = 6000
        private const val NOTIFICATION_FALLBACK_ID = 7001
    }
}
