package com.safeorbit.android.shizuku

import android.content.Context
import android.content.pm.PackageManager
import rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.io.InputStreamReader

object ShizukuController {

    fun isShizukuAvailable(): Boolean {
        return try {
            Shizuku.pingBinder()
        } catch (e: Throwable) {
            false
        }
    }

    fun hasShizukuPermission(): Boolean {
        return try {
            if (!isShizukuAvailable()) return false
            if (Shizuku.isPreV11()) false
            else Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (e: Throwable) {
            false
        }
    }

    fun requestShizukuPermission(requestCode: Int = 1001) {
        try {
            if (isShizukuAvailable() && !hasShizukuPermission()) {
                Shizuku.requestPermission(requestCode)
            }
        } catch (_: Throwable) {
        }
    }

    fun runShellCommand(command: String): Pair<Boolean, String> {
        if (!hasShizukuPermission()) return Pair(false, "Shizuku permission not granted")
        return try {
            val method = Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java
            )
            method.isAccessible = true
            val process = method.invoke(null, arrayOf("sh", "-c", command), null, null) as Process
            val stdout = BufferedReader(InputStreamReader(process.inputStream)).readText()
            val stderr = BufferedReader(InputStreamReader(process.errorStream)).readText()
            val exitCode = process.waitFor()
            if (exitCode == 0) Pair(true, stdout.trim()) else Pair(false, stderr.trim())
        } catch (e: Throwable) {
            Pair(false, e.localizedMessage ?: "Shell error")
        }
    }

    fun autoGrantAllAppPermissions(context: Context): List<String> {
        val pkg = context.packageName
        val results = mutableListOf<String>()
        if (!hasShizukuPermission()) return listOf("Shizuku not active")

        val runtimePerms = listOf(
            "android.permission.ACCESS_FINE_LOCATION",
            "android.permission.ACCESS_COARSE_LOCATION",
            "android.permission.ACCESS_BACKGROUND_LOCATION",
            "android.permission.READ_CALL_LOG",
            "android.permission.READ_SMS",
            "android.permission.POST_NOTIFICATIONS"
        )
        for (perm in runtimePerms) {
            runShellCommand("pm grant $pkg $perm")
        }

        val appOpsCommands = listOf(
            "appops set $pkg GET_USAGE_STATS allow",
            "appops set $pkg SYSTEM_ALERT_WINDOW allow",
            "appops set $pkg ACCESS_RESTRICTED_SETTINGS allow",
            "dumpsys deviceidle whitelist +$pkg"
        )
        for (cmd in appOpsCommands) {
            val (ok, _) = runShellCommand(cmd)
            if (ok) results.add(cmd)
        }
        return results
    }

    fun lockDeviceNow() {
        runShellCommand("input keyevent 26")
    }

    fun rebootDeviceNow() {
        runShellCommand("svc power reboot")
    }

    fun shutdownDeviceNow() {
        runShellCommand("svc power shutdown")
    }

    fun setWifiEnabled(enabled: Boolean) {
        runShellCommand(if (enabled) "svc wifi enable" else "svc wifi disable")
    }

    fun setAppSuspended(packageName: String, suspended: Boolean) {
        if (suspended) {
            runShellCommand("pm suspend --user 0 $packageName")
            runShellCommand("am force-stop $packageName")
        } else {
            runShellCommand("pm unsuspend --user 0 $packageName")
        }
    }
}
