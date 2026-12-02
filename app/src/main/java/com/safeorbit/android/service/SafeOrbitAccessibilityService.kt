package com.safeorbit.android.service

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import com.google.firebase.database.FirebaseDatabase
import com.safeorbit.android.ui.LockOverlayActivity
import com.safeorbit.android.ui.PermanentKioskOverlayManager
import com.safeorbit.android.util.PolicyStateHolder
import com.safeorbit.android.util.SecurityPrefs

class SafeOrbitAccessibilityService : AccessibilityService() {

    private var lastAlertTime = 0L
    private val flaggedKeywords = listOf(
        "suicide", "self harm", "kill myself", "bully", "hate you",
        "porn", "xxx", "nude", "drugs", "weed", "gambling", "betting"
    )

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString() ?: return

        // 1. Permanent Kiosk Freeze enforcement (collapse notification shade + re-enforce overlay)
        if (PolicyStateHolder.kioskFreezeActive) {
            PermanentKioskOverlayManager.syncWithPolicy(this)
            @Suppress("DEPRECATION")
            performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
            if (pkg != packageName) {
                launchShieldOverlay(PolicyStateHolder.kioskMessage, pkg)
            }
            return
        }

        // 2. Prevent tampering in Settings
        if (pkg == "com.android.settings") {
            val textJoined = event.text.joinToString(" ").lowercase()
            if (textJoined.contains("safeorbit") &&
                (textJoined.contains("uninstall") || textJoined.contains("force stop") || textJoined.contains("clear data"))
            ) {
                performGlobalAction(GLOBAL_ACTION_HOME)
                return
            }
        }

        // 3. App Restriction & Daily Limit Check
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val (blocked, reason) = PolicyStateHolder.isPackageBlockedNow(pkg)
            if (blocked) {
                launchShieldOverlay(reason, pkg)
                return
            }
        }

        // 4. Social & Search Keyword Detection
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        ) {
            val content = event.text.joinToString(" ").lowercase()
            if (content.length >= 4) {
                val hit = flaggedKeywords.firstOrNull { content.contains(it) }
                if (hit != null && System.currentTimeMillis() - lastAlertTime > 30_000L) {
                    lastAlertTime = System.currentTimeMillis()
                    reportKeywordAlert(pkg, hit)
                }
            }
        }
    }

    private fun launchShieldOverlay(reason: String, pkg: String) {
        val intent = Intent(this, LockOverlayActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("reason", reason)
            putExtra("blocked_pkg", pkg)
        }
        startActivity(intent)
    }

    private fun reportKeywordAlert(pkg: String, keyword: String) {
        val prefs = SecurityPrefs(this)
        val parentUid = prefs.getBoundParentUid() ?: return
        val deviceId = prefs.getDeviceId()
        FirebaseDatabase.getInstance().reference
            .child("parents").child(parentUid)
            .child("children").child(deviceId)
            .child("activityLogs").push().setValue(
                mapOf(
                    "timestamp" to System.currentTimeMillis(),
                    "title" to "Keyword Alert ($pkg)",
                    "detail" to "Detected flagged keyword: '$keyword'"
                )
            )
    }

    override fun onInterrupt() {}
}
