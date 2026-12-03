package com.safeorbit.android.util

import android.content.Context
import android.os.Build
import com.google.firebase.database.FirebaseDatabase
import java.security.SecureRandom

object SecurePairingManager {
    const val EXPIRY_DURATION_MS = 5 * 60 * 1000L // 5 Minutes
    private const val CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    private val random = SecureRandom()

    fun generateSecure8DigitCode(): String {
        val sb = StringBuilder(8)
        for (i in 0 until 8) {
            sb.append(CHARS[random.nextInt(CHARS.length)])
        }
        return sb.toString()
    }

    fun publishTimedPairingCode(
        context: Context,
        oldCode: String?,
        childName: String,
        childEmail: String,
        onGenerated: (code: String, expiresAt: Long) -> Unit
    ) {
        val db = FirebaseDatabase.getInstance().reference
        val prefs = SecurityPrefs(context)
        val deviceId = prefs.getDeviceId()

        if (!oldCode.isNullOrBlank()) {
            db.child("child_pairing_codes").child(oldCode).removeValue()
        }

        val newCode = generateSecure8DigitCode()
        val now = System.currentTimeMillis()
        val expiresAt = now + EXPIRY_DURATION_MS

        val payload = mapOf(
            "deviceId" to deviceId,
            "childName" to childName,
            "childEmail" to childEmail,
            "deviceModel" to "${Build.MANUFACTURER} ${Build.MODEL}",
            "createdAt" to now,
            "expiresAt" to expiresAt,
            "used" to false
        )

        db.child("child_pairing_codes").child(newCode).setValue(payload)
            .addOnSuccessListener {
                onGenerated(newCode, expiresAt)
            }
    }

    fun expireCodeNow(code: String?) {
        if (code.isNullOrBlank()) return
        FirebaseDatabase.getInstance().reference
            .child("child_pairing_codes")
            .child(code)
            .removeValue()
    }
}
