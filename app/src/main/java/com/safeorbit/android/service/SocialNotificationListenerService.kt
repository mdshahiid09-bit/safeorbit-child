package com.safeorbit.android.service

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.google.firebase.database.FirebaseDatabase
import com.safeorbit.android.util.SecurityPrefs

class SocialNotificationListenerService : NotificationListenerService() {

    private val monitoredSocialApps = setOf(
        "com.instagram.android",
        "com.whatsapp",
        "com.snapchat.android",
        "com.google.android.youtube",
        "org.telegram.messenger",
        "com.discord"
    )

    private val alertKeywords = listOf(
        "suicide", "self harm", "bully", "idiot", "stupid", "kill",
        "nude", "xxx", "meet alone", "secret", "drugs", "weed"
    )

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val pkg = sbn.packageName ?: return
        if (pkg !in monitoredSocialApps) return

        val extras = sbn.notification?.extras ?: return
        val title = extras.getCharSequence("android.title")?.toString() ?: ""
        val text = extras.getCharSequence("android.text")?.toString() ?: ""
        val combined = "$title $text".lowercase()

        val matched = alertKeywords.firstOrNull { combined.contains(it) } ?: return
        val prefs = SecurityPrefs(this)
        val parentUid = prefs.getBoundParentUid() ?: return
        val deviceId = prefs.getDeviceId()

        FirebaseDatabase.getInstance().reference
            .child("parents").child(parentUid)
            .child("children").child(deviceId)
            .child("activityLogs").push().setValue(
                mapOf(
                    "timestamp" to System.currentTimeMillis(),
                    "title" to "Social Alert (${pkg.substringAfterLast('.')})",
                    "detail" to "Keyword '$matched' in notification from $title"
                )
            )
    }
}
