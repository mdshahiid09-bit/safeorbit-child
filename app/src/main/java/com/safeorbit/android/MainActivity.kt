package com.safeorbit.android

import android.content.Context
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ServerValue
import com.google.firebase.database.ValueEventListener
import com.safeorbit.android.ui.SafeOrbitSplashWrapper
import kotlinx.coroutines.delay
import java.security.SecureRandom
import java.util.UUID

class MainActivity : ComponentActivity() {

    companion object {
        private const val RTDB_URL = "https://safe-orbit-341ca-default-rtdb.firebaseio.com"
        private const val PREFS_NAME = "safeorbit_prefs"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_PAIRED = "is_paired"
        private const val PAIRING_TTL_MS = 5 * 60 * 1000L
    }

    private lateinit var database: FirebaseDatabase
    private lateinit var deviceId: String
    private var presenceListener: ValueEventListener? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        database = FirebaseDatabase.getInstance(RTDB_URL)
        deviceId = getOrCreateDeviceId()
        setupRealtimePresence()

        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    SafeOrbitSplashWrapper {
                        SafeOrbitHomeScreen(
                            deviceId = deviceId,
                            database = database,
                            initialPaired = isPaired(),
                            onPairingChanged = { paired -> setPaired(paired) },
                            onSecureFlagChange = { secure -> setSecureWindow(secure) }
                        )
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        updateHeartbeat()
    }

    override fun onDestroy() {
        presenceListener?.let {
            database.getReference(".info/connected").removeEventListener(it)
        }
        super.onDestroy()
    }

    private fun setSecureWindow(enabled: Boolean) {
        if (enabled) {
            window.setFlags(
                WindowManager.LayoutParams.FLAG_SECURE,
                WindowManager.LayoutParams.FLAG_SECURE
            )
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    private fun getOrCreateDeviceId(): String {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val existing = prefs.getString(KEY_DEVICE_ID, null)
        if (!existing.isNullOrBlank()) return existing
        val generated = "child_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        prefs.edit().putString(KEY_DEVICE_ID, generated).apply()
        return generated
    }

    private fun isPaired(): Boolean =
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_PAIRED, false)

    private fun setPaired(paired: Boolean) {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_PAIRED, paired)
            .apply()
    }

    private fun setupRealtimePresence() {
        val statusRef = database.getReference("devices/$deviceId/status")
        val connectedRef = database.getReference(".info/connected")

        presenceListener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val connected = snapshot.getValue(Boolean::class.java) ?: false
                if (connected) {
                    val offlinePayload = mapOf(
                        "isOnline" to false,
                        "lastSeen" to ServerValue.TIMESTAMP
                    )
                    statusRef.onDisconnect().updateChildren(offlinePayload)

                    val onlinePayload = mapOf(
                        "isOnline" to true,
                        "lastSeen" to ServerValue.TIMESTAMP,
                        "deviceId" to deviceId
                    )
                    statusRef.updateChildren(onlinePayload)
                }
            }

            override fun onCancelled(error: DatabaseError) = Unit
        }

        presenceListener?.let { connectedRef.addValueEventListener(it) }
    }

    private fun updateHeartbeat() {
        database.getReference("devices/$deviceId/status").updateChildren(
            mapOf(
                "isOnline" to true,
                "lastSeen" to ServerValue.TIMESTAMP
            )
        )
    }
}

@Composable
private fun SafeOrbitHomeScreen(
    deviceId: String,
    database: FirebaseDatabase,
    initialPaired: Boolean,
    onPairingChanged: (Boolean) -> Unit,
    onSecureFlagChange: (Boolean) -> Unit
) {
    var paired by remember { mutableStateOf(initialPaired) }
    var pairingCode by remember { mutableStateOf("") }
    var expiresAt by remember { mutableLongStateOf(0L) }
    var secondsLeft by remember { mutableLongStateOf(0L) }

    DisposableEffect(paired) {
        onSecureFlagChange(!paired)
        onDispose { onSecureFlagChange(false) }
    }

    LaunchedEffect(deviceId) {
        val pairedRef = database.getReference("devices/$deviceId/status/paired")
        pairedRef.addValueEventListener(object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val remotePaired = snapshot.getValue(Boolean::class.java) ?: false
                paired = remotePaired
                onPairingChanged(remotePaired)
                if (remotePaired && pairingCode.isNotEmpty()) {
                    database.getReference("pairing_codes/$pairingCode").removeValue()
                    pairingCode = ""
                    expiresAt = 0L
                }
            }

            override fun onCancelled(error: DatabaseError) = Unit
        })
    }

    fun generateNewPairingCode() {
        if (pairingCode.isNotEmpty()) {
            database.getReference("pairing_codes/$pairingCode").removeValue()
        }
        val random = SecureRandom()
        val code = buildString {
            repeat(8) { append(random.nextInt(10)) }
        }
        val now = System.currentTimeMillis()
        val expiry = now + 5 * 60 * 1000L
        pairingCode = code
        expiresAt = expiry
        database.getReference("pairing_codes/$code").setValue(
            mapOf(
                "deviceId" to deviceId,
                "createdAt" to now,
                "expiresAt" to expiry
            )
        )
    }

    LaunchedEffect(paired, pairingCode, expiresAt) {
        if (!paired && pairingCode.isEmpty()) {
            generateNewPairingCode()
        }
        while (!paired && expiresAt > 0L) {
            val remaining = ((expiresAt - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L)
            secondsLeft = remaining
            if (remaining == 0L) {
                database.getReference("pairing_codes/$pairingCode").removeValue()
                pairingCode = ""
                expiresAt = 0L
                break
            }
            delay(1000L)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = "SafeOrbit Protection",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold
        )
        Spacer(modifier = Modifier.height(16.dp))

        if (paired) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
            ) {
                Column(modifier = Modifier.padding(20.dp)) {
                    Text(
                        text = "Connected to Vigilant Care",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Device ID: $deviceId\nProtection remains active until disconnected from the Parent app.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        } else {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "One-Time Pairing Code",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = if (pairingCode.length == 8) {
                            "${pairingCode.substring(0, 4)} ${pairingCode.substring(4, 8)}"
                        } else {
                            "Expired"
                        },
                        fontSize = 32.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 4.sp
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    val mins = secondsLeft / 60
                    val secs = secondsLeft % 60
                    Text(
                        text = if (secondsLeft > 0) {
                            "Expires in %d:%02d • Screenshots blocked".format(mins, secs)
                        } else {
                            "Code expired. Generate a new one."
                        },
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Button(onClick = { generateNewPairingCode() }) {
                        Text("Generate New Code")
                    }
                }
            }
        }
    }
}
