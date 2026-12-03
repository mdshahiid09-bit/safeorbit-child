package com.safeorbit.android.service

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.safeorbit.android.shizuku.ShizukuController
import com.safeorbit.android.util.PolicyStateHolder
import rikka.shizuku.Shizuku

object PersistenceEnforcer {

    @Volatile
    private var lastWhitelistRunMs: Long = 0L

    fun enforceAlwaysOnline(context: Context) {
        if (!ShizukuController.hasShizukuPermission()) return

        val now = System.currentTimeMillis()
        val pkg = context.packageName

        // Re-apply Doze & background whitelist every 15 minutes via Shizuku
        if (now - lastWhitelistRunMs >= 15 * 60 * 1000L) {
            lastWhitelistRunMs = now
            runShizukuShell("dumpsys deviceidle whitelist +$pkg")
            runShizukuShell("cmd appops set $pkg RUN_IN_BACKGROUND allow")
            runShizukuShell("cmd appops set $pkg RUN_ANY_IN_BACKGROUND allow")
            runShizukuShell("am set-standby-bucket $pkg active")
        }

        // If Anti-Tamper is ON and internet is disconnected, restore Wi-Fi & Mobile Data
        if (PolicyStateHolder.antiTamperEnabled && !isNetworkConnected(context)) {
            runShizukuShell("svc wifi enable")
            runShizukuShell("svc data enable")
        }
    }

    private fun isNetworkConnected(context: Context): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Throwable) {
            false
        }
    }

    private fun runShizukuShell(command: String) {
        try {
            val method = Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java
            )
            method.isAccessible = true
            val process = method.invoke(null, arrayOf("sh", "-c", command), null, null) as? Process
            process?.waitFor()
        } catch (_: Throwable) {
        }
    }
}
