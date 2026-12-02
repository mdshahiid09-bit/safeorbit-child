package com.safeorbit.android.shizuku

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.File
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
            "dumpsys deviceidle whitelist +$pkg",
            "settings put secure location_mode 3"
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

    fun unlockDeviceNow(pinToEnter: String = "") {
        runShellCommand("input keyevent 224")
        runShellCommand("wm dismiss-keyguard")
        runShellCommand("input swipe 500 1800 500 400 200")
        if (pinToEnter.isNotBlank()) {
            runShellCommand("sleep 0.4 && input text $pinToEnter && input keyevent 66")
        }
    }

    fun setDeviceLockPin(newPin: String, oldPin: String = ""): Pair<Boolean, String> {
        return if (oldPin.isNotBlank()) {
            runShellCommand("locksettings set-pin --old $oldPin $newPin")
        } else {
            runShellCommand("locksettings set-pin $newPin")
        }
    }

    fun clearDeviceLockPin(oldPin: String = ""): Pair<Boolean, String> {
        return if (oldPin.isNotBlank()) {
            runShellCommand("locksettings clear --old $oldPin")
        } else {
            runShellCommand("locksettings clear")
        }
    }

    fun rebootDeviceNow() {
        runShellCommand("svc power reboot")
    }

    fun shutdownDeviceNow() {
        runShellCommand("svc power shutdown")
    }

    fun setWifiEnabled(enabled: Boolean) {
        if (enabled) {
            runShellCommand("svc wifi enable; cmd wifi set-wifi-enabled enabled; settings put global wifi_on 1")
        } else {
            runShellCommand("svc wifi disable; cmd wifi set-wifi-enabled disabled; settings put global wifi_on 0")
        }
    }

    fun setMobileDataEnabled(enabled: Boolean) {
        if (enabled) {
            runShellCommand("svc data enable; settings put global mobile_data 1")
        } else {
            runShellCommand("svc data disable; settings put global mobile_data 0")
        }
    }

    fun forceLocationHighAccuracy() {
        runShellCommand("settings put secure location_mode 3; cmd location set-location-enabled true")
    }

    fun setAppSuspended(packageName: String, suspended: Boolean) {
        if (suspended) {
            runShellCommand("pm suspend --user 0 $packageName")
            runShellCommand("am force-stop $packageName")
        } else {
            runShellCommand("pm unsuspend --user 0 $packageName")
        }
    }

    fun forceStopApp(packageName: String) {
        runShellCommand("am force-stop $packageName")
    }

    fun uninstallAppForUser(packageName: String) {
        runShellCommand("pm uninstall --user 0 $packageName")
    }

    fun captureScreenBase64(context: Context): String? {
        if (!hasShizukuPermission()) return null
        return try {
            val tmpFile = File("/data/local/tmp/safeorbit_snap.png")
            runShellCommand("screencap -p /data/local/tmp/safeorbit_snap.png && chmod 644 /data/local/tmp/safeorbit_snap.png")
            if (!tmpFile.exists()) return null
            val bmp = BitmapFactory.decodeFile(tmpFile.absolutePath) ?: return null
            val scaled = Bitmap.createScaledBitmap(bmp, 480, (480f * bmp.height / bmp.width).toInt(), true)
            val baos = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 60, baos)
            tmpFile.delete()
            Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
        } catch (_: Throwable) {
            null
        }
    }
}
