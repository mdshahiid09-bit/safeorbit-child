package com.safeorbit.android.util

import android.content.Context
import android.provider.Settings
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import android.util.Base64

class SecurityPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("safeorbit_secure_prefs", Context.MODE_PRIVATE)
    private val androidId = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID) ?: "safeorbit_device"

    fun getDeviceId(): String {
        var id = prefs.getString("device_id", null)
        if (id == null) {
            id = "child_" + sha256(androidId).take(16)
            prefs.edit().putString("device_id", id).apply()
        }
        return id
    }

    fun getOrCreatePairingCode(): String {
        var code = prefs.getString("pairing_code", null)
        if (code == null) {
            val chars = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
            val rnd = SecureRandom()
            val raw = (1..8).map { chars[rnd.nextInt(chars.length)] }.joinToString("")
            code = "${raw.substring(0, 4)}-${raw.substring(4, 8)}"
            prefs.edit().putString("pairing_code", code).apply()
        }
        return code
    }

    fun getRawPairingCode(): String = getOrCreatePairingCode().replace("-", "")

    fun getEncryptedPairingPayload(uid: String, email: String): String {
        val raw = "SAFEORBIT|${getRawPairingCode()}|${getDeviceId()}|$uid|$email"
        return encryptAes(raw)
    }

    fun sha256(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun encryptAes(plainText: String): String {
        return try {
            val keyBytes = sha256("SafeOrbit_2026_SecretKey").take(16).toByteArray(Charsets.UTF_8)
            val keySpec = SecretKeySpec(keyBytes, "AES")
            val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
            cipher.init(Cipher.ENCRYPT_MODE, keySpec)
            Base64.encodeToString(cipher.doFinal(plainText.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        } catch (e: Exception) {
            plainText
        }
    }

    // PIN & Biometric Lock
    fun setAppPin(pin: String) {
        prefs.edit().putString("pin_hash", sha256(pin)).apply()
    }

    fun hasPinSet(): Boolean = !prefs.getString("pin_hash", null).isNullOrEmpty()

    fun verifyPin(pin: String): Boolean {
        val saved = prefs.getString("pin_hash", null) ?: return true
        return saved == sha256(pin)
    }

    fun clearPin() {
        prefs.edit().remove("pin_hash").putBoolean("biometric_enabled", false).apply()
    }

    fun setBiometricEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("biometric_enabled", enabled).apply()
    }

    fun isBiometricEnabled(): Boolean = prefs.getBoolean("biometric_enabled", false)

    // Bound Parent Info
    fun saveBoundParent(parentUid: String, parentEmail: String) {
        prefs.edit()
            .putString("bound_parent_uid", parentUid)
            .putString("bound_parent_email", parentEmail)
            .apply()
    }

    fun getBoundParentUid(): String? = prefs.getString("bound_parent_uid", null)
    fun getBoundParentEmail(): String? = prefs.getString("bound_parent_email", null)
    fun isBound(): Boolean = !getBoundParentUid().isNullOrEmpty()
}
