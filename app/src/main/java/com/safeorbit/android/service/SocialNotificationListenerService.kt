package com.safeorbit.android.service

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.google.firebase.database.FirebaseDatabase
import com.safeorbit.android.util.PolicyStateHolder
import com.safeorbit.android.util.SecurityPrefs

class SocialNotificationListenerService : NotificationListenerService() {

    private var lastMirroredSig = ""
    private var lastMirroredAt = 0L

    private val monitoredSocialApps = mapOf(
        "com.instagram.android" to "Instagram",
        "com.whatsapp" to "WhatsApp",
        "com.whatsapp.w4b" to "WhatsApp Biz",
        "com.snapchat.android" to "Snapchat",
        "com.google.android.youtube" to "YouTube",
        "org.telegram.messenger" to "Telegram",
        "com.discord" to "Discord",
        "com.facebook.orca" to "Messenger",
        "com.google.android.apps.messaging" to "Messages",
        "com.android.mms" to "SMS",
        "com.samsung.android.messaging" to "Messages",
        "com.vivo.message" to "Messages"
    )

    private val alertKeywords = listOf(
        "suicide", "self harm", "bully", "idiot", "stupid", "kill",
        "nude", "xxx", "meet alone", "secret", "drugs", "weed"
    )

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val pkg = sbn.packageName ?: return
        val appLabel = monitoredSocialApps[pkg] ?: return

        val extras = sbn.notification?.extras ?: return
        val title = extras.getCharSequence("android.title")?.toString()?.trim() ?: ""
        val text = extras.getCharSequence("android.text")?.toString()?.trim() ?: ""
        if (title.isBlank() && text.isBlank()) return

        val prefs = SecurityPrefs(this)
        val parentUid = prefs.getBoundParentUid() ?: return
        val deviceId = prefs.getDeviceId()
        val logsRef = FirebaseDatabase.getInstance().reference
            .child("parents").child(parentUid)
            .child("children").child(deviceId)
            .child("activityLogs")

        val combined = "$title $text".lowercase()
        val matched = alertKeywords.firstOrNull { combined.contains(it) }
        if (matched != null) {
            logsRef.push().setValue(
                mapOf(
                    "timestamp" to System.currentTimeMillis(),
                    "title" to "Social Alert ($appLabel)",
                    "detail" to "Keyword '$matched' in notification from $title"
                )
            )
            return
        }

        if (PolicyStateHolder.notificationMirrorEnabled) {
            val sig = "$pkg|$title|$text"
            val now = System.currentTimeMillis()
            if (sig == lastMirroredSig && (now - lastMirroredAt) < 4_000L) return
            lastMirroredSig = sig
            lastMirroredAt = now

            logsRef.push().setValue(
                mapOf(
                    "timestamp" to now,
                    "title" to "Notif ($appLabel): ${title.take(32)}",
                    "detail" to text.take(120)
                )
            )
        }
    }
}
