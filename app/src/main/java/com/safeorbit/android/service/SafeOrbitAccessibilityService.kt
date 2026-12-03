package com.safeorbit.android.service

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import androidx.core.content.ContextCompat
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.google.firebase.database.FirebaseDatabase
import com.safeorbit.android.ui.LockOverlayActivity
import com.safeorbit.android.ui.PermanentKioskOverlayManager
import com.safeorbit.android.util.PolicyStateHolder
import com.safeorbit.android.util.SecurityPrefs

class SafeOrbitAccessibilityService : AccessibilityService() {

    private var lastAlertTime = 0L
    private var lastTamperTime = 0L
    private var lastReportedPkg = ""
    private var lastReportedPkgAt = 0L
    private var lastServiceKeepAliveAt = 0L

    private val flaggedKeywords = listOf(
        "suicide", "self harm", "kill myself", "bully", "hate you",
        "porn", "xxx", "nude", "drugs", "weed", "gambling", "betting"
    )

    override fun onServiceConnected() {
        super.onServiceConnected()
        reviveGuardService()
    }

    private fun reviveGuardService() {
        val now = System.currentTimeMillis()
        if (now - lastServiceKeepAliveAt < 60_000L) return
        lastServiceKeepAliveAt = now
        try {
            ContextCompat.startForegroundService(this, Intent(this, ChildGuardService::class.java))
        } catch (_: Throwable) {
        }
    }

    private var lastServiceCheckMs = 0L

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val now = System.currentTimeMillis()
        if (!ChildGuardService.isRunning && now - lastServiceCheckMs > 10_000L) {
            lastServiceCheckMs = now
            try {
                androidx.core.content.ContextCompat.startForegroundService(
                    this,
                    android.content.Intent(this, ChildGuardService::class.java)
                )
            } catch (_: Throwable) {}
        }
        reviveGuardService()
        if (event == null) return
        val pkg = event.packageName?.toString() ?: return

        // 1. Permanent Kiosk Freeze enforcement
        if (PolicyStateHolder.kioskFreezeActive) {
            PermanentKioskOverlayManager.syncWithPolicy(this)
            @Suppress("DEPRECATION")
            performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
            if (pkg != packageName) {
                launchShieldOverlay(PolicyStateHolder.kioskMessage, pkg)
            }
            return
        }

        // 2. Settings & Factory Reset Anti-Bypass Shield
        if (PolicyStateHolder.antiTamperEnabled &&
            (pkg == "com.android.settings" || pkg == "com.google.android.packageinstaller" || pkg == "com.android.packageinstaller")
        ) {
            val screenText = buildString {
                append(event.text.joinToString(" "))
                append(" ")
                collectWindowText(rootInActiveWindow, this, 0)
            }.lowercase()

            val isFactoryReset = screenText.contains("factory reset") ||
                screenText.contains("erase all data") ||
                screenText.contains("reset all data")

            val isSafeOrbitTamper = screenText.contains("safeorbit") && (
                screenText.contains("uninstall") ||
                screenText.contains("force stop") ||
                screenText.contains("clear data") ||
                screenText.contains("clear storage") ||
                screenText.contains("deactivate") ||
                screenText.contains("device admin")
            )

            if (isFactoryReset || isSafeOrbitTamper) {
                performGlobalAction(GLOBAL_ACTION_HOME)
                val now = System.currentTimeMillis()
                if (now - lastTamperTime > 15_000L) {
                    lastTamperTime = now
                    val detail = if (isFactoryReset) {
                        "Blocked attempt to open Factory Reset in Settings."
                    } else {
                        "Blocked attempt to uninstall/disable SafeOrbit in Settings."
                    }
                    reportAlert("Tamper Shield Alert", detail)
                }
                return
            }
        }

        // 3. Real-Time Live Active App Push + App Restriction Check
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            pushLiveActiveApp(pkg)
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
                    reportAlert("Keyword Alert ($pkg)", "Detected flagged keyword: '$hit'")
                }
            }
        }
    }

    private fun pushLiveActiveApp(pkg: String) {
        if (pkg.isBlank() || pkg == "com.android.systemui") return
        val now = System.currentTimeMillis()
        if (pkg == lastReportedPkg && (now - lastReportedPkgAt) < 1500L) return
        lastReportedPkg = pkg
        lastReportedPkgAt = now

        val prefs = SecurityPrefs(this)
        val parentUid = prefs.getBoundParentUid() ?: return
        val deviceId = prefs.getDeviceId()
        val label = try {
            val ai = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(ai).toString()
        } catch (_: Exception) {
            pkg.substringAfterLast('.')
        }
        FirebaseDatabase.getInstance().reference
            .child("parents").child(parentUid)
            .child("children").child(deviceId)
            .updateChildren(
                mapOf(
                    "currentApp" to pkg,
                    "currentAppLabel" to label,
                    "lastSeen" to now,
                    "online" to true
                )
            )
    }

    private fun collectWindowText(node: AccessibilityNodeInfo?, sb: StringBuilder, depth: Int) {
        if (node == null || depth > 4 || sb.length > 600) return
        node.text?.let { sb.append(it).append(' ') }
        node.contentDescription?.let { sb.append(it).append(' ') }
        for (i in 0 until node.childCount) {
            collectWindowText(node.getChild(i), sb, depth + 1)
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

    private fun reportAlert(title: String, detail: String) {
        val prefs = SecurityPrefs(this)
        val parentUid = prefs.getBoundParentUid() ?: return
        val deviceId = prefs.getDeviceId()
        FirebaseDatabase.getInstance().reference
            .child("parents").child(parentUid)
            .child("children").child(deviceId)
            .child("activityLogs").push().setValue(
                mapOf(
                    "timestamp" to System.currentTimeMillis(),
                    "title" to title,
                    "detail" to detail
                )
            )
    }

    override fun onInterrupt() {}
}
