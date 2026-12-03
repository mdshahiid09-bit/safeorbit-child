package com.safeorbit.android.shizuku

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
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

    private fun startShizukuProcess(command: String): Process {
        val method = Shizuku::class.java.getDeclaredMethod(
            "newProcess",
            Array<String>::class.java,
            Array<String>::class.java,
            String::class.java
        )
        method.isAccessible = true
        return method.invoke(null, arrayOf("sh", "-c", command), null, null) as Process
    }

    fun runShellCommand(command: String): Pair<Boolean, String> {
        if (!hasShizukuPermission()) return Pair(false, "Shizuku not active")
        return try {
            val process = startShizukuProcess(command)
            val stdout = BufferedReader(InputStreamReader(process.inputStream)).readText()
            val stderr = BufferedReader(InputStreamReader(process.errorStream)).readText()
            val exitCode = process.waitFor()
            if (exitCode == 0) Pair(true, stdout.trim())
            else Pair(false, (stderr.ifBlank { stdout }).trim())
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
            "android.permission.POST_NOTIFICATIONS",
            "android.permission.RECORD_AUDIO"
        )
        for (perm in runtimePerms) {
            runShellCommand("pm grant $pkg $perm")
        }

        val appOpsCommands = listOf(
            "appops set $pkg GET_USAGE_STATS allow",
            "appops set $pkg SYSTEM_ALERT_WINDOW allow",
            "appops set $pkg ACCESS_RESTRICTED_SETTINGS allow",
            "dumpsys deviceidle whitelist +$pkg",
            "am set-standby-bucket $pkg active",
            "appops set $pkg RUN_IN_BACKGROUND allow",
            "appops set $pkg RUN_ANY_IN_BACKGROUND allow",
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
        val cmd = if (oldPin.isNotBlank()) {
            "locksettings set-pin --user 0 --old $oldPin $newPin || locksettings set-pin --old $oldPin $newPin"
        } else {
            "locksettings set-pin --user 0 $newPin || locksettings set-pin $newPin"
        }
        return runShellCommand(cmd)
    }

    fun clearDeviceLockPin(oldPin: String = ""): Pair<Boolean, String> {
        val cmd = if (oldPin.isNotBlank()) {
            "locksettings clear --user 0 --old $oldPin || locksettings clear --old $oldPin"
        } else {
            "locksettings clear --user 0 || locksettings clear"
        }
        return runShellCommand(cmd)
    }

    fun rebootDeviceNow() {
        runShellCommand("svc power reboot")
    }

    fun shutdownDeviceNow() {
        runShellCommand("svc power shutdown")
    }

    fun setWifiEnabled(enabled: Boolean): Pair<Boolean, String> {
        return if (enabled) {
            runShellCommand("svc wifi enable || cmd wifi set-wifi-enabled enabled; settings put global wifi_on 1")
        } else {
            runShellCommand("svc wifi disable || cmd wifi set-wifi-enabled disabled; settings put global wifi_on 0")
        }
    }

    fun setMobileDataEnabled(enabled: Boolean): Pair<Boolean, String> {
        return if (enabled) {
            runShellCommand("svc data enable || cmd phone data enable; settings put global mobile_data 1")
        } else {
            runShellCommand("svc data disable || cmd phone data disable; settings put global mobile_data 0")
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

    fun setMediaMute(muted: Boolean) {
        if (muted) {
            runShellCommand("cmd media_session volume --stream 3 --set 0")
        } else {
            runShellCommand("cmd media_session volume --stream 3 --set 8")
        }
    }

    fun setScreenBrightness(level: Int) {
        val safeLevel = level.coerceIn(10, 255)
        runShellCommand("settings put system screen_brightness_mode 0; settings put system screen_brightness $safeLevel")
    }

    fun setStudyDndEnabled(enabled: Boolean) {
        runShellCommand(if (enabled) "cmd notification set_dnd priority" else "cmd notification set_dnd off")
    }

    fun setPrivateDnsFamilyBlock(enabled: Boolean): Pair<Boolean, String> {
        return if (enabled) {
            runShellCommand("settings put global private_dns_mode hostname; settings put global private_dns_specifier family.adguard-dns.com")
        } else {
            runShellCommand("settings put global private_dns_mode opportunistic")
        }
    }

    fun forceNormalRingMode(): Pair<Boolean, String> {
        return runShellCommand("cmd notification set_dnd off; cmd audio set-ringer-mode NORMAL; cmd media_session volume --stream 2 --set 15")
    }

    fun disableAirplaneMode(): Pair<Boolean, String> {
        return runShellCommand("cmd connectivity airplane-mode disable; settings put global airplane_mode_on 0; am broadcast -a android.intent.action.AIRPLANE_MODE --ez state false")
    }

    fun captureScreenBase64(context: Context): String? {
        if (!hasShizukuPermission()) return null
        return try {
            val process = startShizukuProcess("screencap -p")
            val rawBytes = process.inputStream.readBytes()
            process.waitFor()
            if (rawBytes.isEmpty()) return null
            val bmp = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size) ?: return null
            val targetW = 480
            val targetH = (targetW.toFloat() * bmp.height / bmp.width).toInt().coerceAtLeast(1)
            val scaled = Bitmap.createScaledBitmap(bmp, targetW, targetH, true)
            bmp.recycle()
            val baos = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 60, baos)
            scaled.recycle()
            Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
        } catch (_: Throwable) {
            null
        }
    }
}
