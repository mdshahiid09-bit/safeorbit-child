package com.safeorbit.android.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.safeorbit.android.ui.theme.SafeOrbitTheme
import com.safeorbit.android.util.PolicyStateHolder
import com.safeorbit.android.util.SecurityPrefs
import com.google.firebase.database.FirebaseDatabase

class LockOverlayActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (!PolicyStateHolder.kioskFreezeActive) {
                    performGlobalHome()
                }
            }
        })

        val reason = intent.getStringExtra("reason") ?: "Device is locked by Parent Control."
        val blockedPkg = intent.getStringExtra("blocked_pkg") ?: ""
        val prefs = SecurityPrefs(this)

        setContent {
            SafeOrbitTheme {
                var requestSent by remember { mutableStateOf(false) }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background)
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Card(
                        shape = RoundedCornerShape(28.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(28.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.errorContainer,
                                modifier = Modifier.size(80.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Rounded.Lock,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(40.dp)
                                    )
                                }
                            }

                            Text(
                                text = "SafeOrbit Shield Active",
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Bold
                            )

                            Text(
                                text = reason,
                                style = MaterialTheme.typography.bodyLarge,
                                textAlign = TextAlign.Center,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            if (!PolicyStateHolder.kioskFreezeActive && blockedPkg.isNotEmpty()) {
                                OutlinedButton(
                                    onClick = {
                                        val parentUid = prefs.getBoundParentUid()
                                        val deviceId = prefs.getDeviceId()
                                        if (!parentUid.isNullOrEmpty()) {
                                            FirebaseDatabase.getInstance().reference
                                                .child("parents").child(parentUid)
                                                .child("children").child(deviceId)
                                                .child("activityLogs").push().setValue(
                                                    mapOf(
                                                        "timestamp" to System.currentTimeMillis(),
                                                        "title" to "Extra Time Requested",
                                                        "detail" to "Child requested +15 mins for $blockedPkg"
                                                    )
                                                )
                                            requestSent = true
                                        }
                                    },
                                    enabled = !requestSent,
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(Icons.Rounded.Timer, contentDescription = null)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(if (requestSent) "Request Sent to Parent" else "Request +15 Mins Extra")
                                }

                                Button(
                                    onClick = { performGlobalHome() },
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("Return to Home Screen")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun performGlobalHome() {
        val homeIntent = android.content.Intent(android.content.Intent.ACTION_MAIN).apply {
            addCategory(android.content.Intent.CATEGORY_HOME)
            flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK
        }
        startActivity(homeIntent)
        finish()
    }
}
