package com.safeorbit.android.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.app.admin.DevicePolicyManager
import android.app.usage.UsageStatsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.Geocoder
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.provider.CallLog
import android.provider.Telephony
import androidx.core.app.NotificationCompat
import android.content.pm.ServiceInfo
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.location.*
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.database.*
import com.safeorbit.android.admin.SafeOrbitDeviceAdminReceiver
import com.safeorbit.android.shizuku.ShizukuController
import com.safeorbit.android.ui.LockOverlayActivity
import com.safeorbit.android.util.AppRule
import com.safeorbit.android.util.PolicyStateHolder
import com.safeorbit.android.util.SecurityPrefs
import kotlinx.coroutines.*
import java.util.*

class ChildGuardService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var prefs: SecurityPrefs
    private val db = FirebaseDatabase.getInstance().reference
    private lateinit var fusedLocationClient: FusedLocationProviderClient
    private var sirenRingtone: Ringtone? = null
    private var lastHandledRebootTs = 0L
    private var lastHandledShutdownTs = 0L

    override fun onCreate() {
        super.onCreate()
        prefs = SecurityPrefs(this)
        fusedLocationClient = LocationServices.getFusedLocationProviderClient(this)
        startForegroundNotification()
        startLocationUpdates()
        startCommandAndPolicySync()
        startPeriodicTelemetryLoop()
    }

    private fun startForegroundNotification() {
        val channelId = "safeorbit_guard_channel"
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "SafeOrbit Active Protection",
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(channel)
        }
        val notification: Notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("SafeOrbit Protection Active")
            .setContentText("Device wellbeing & safety sync running")
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setOngoing(true)
            .build()

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(
                    this,
                    101,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(101, notification)
            }
        } catch (_: Throwable) {
        }
    }

    @SuppressLint("MissingPermission")
    private fun startLocationUpdates() {
        val hasFine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!hasFine) return

        val req = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 30_000L)
            .setMinUpdateIntervalMillis(15_000L)
            .build()

        fusedLocationClient.requestLocationUpdates(req, object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                val loc = result.lastLocation ?: return
                val parentUid = prefs.getBoundParentUid() ?: return
                val deviceId = prefs.getDeviceId()
                val addressText = resolveAddress(loc.latitude, loc.longitude)

                val childRef = db.child("parents").child(parentUid).child("children").child(deviceId)
                childRef.updateChildren(
                    mapOf(
                        "latitude" to loc.latitude,
                        "longitude" to loc.longitude,
                        "locationAddress" to addressText,
                        "locationUpdatedAt" to System.currentTimeMillis()
                    )
                )
            }
        }, Looper.getMainLooper())
    }

    private fun resolveAddress(lat: Double, lng: Double): String {
        return try {
            @Suppress("DEPRECATION")
            val list = Geocoder(this, Locale.getDefault()).getFromLocation(lat, lng, 1)
            list?.firstOrNull()?.getAddressLine(0) ?: "Lat: $lat, Lng: $lng"
        } catch (_: Exception) {
            "Lat: $lat, Lng: $lng"
        }
    }

    private fun startCommandAndPolicySync() {
        val user = FirebaseAuth.getInstance().currentUser
        val deviceId = prefs.getDeviceId()

        // Watch pairing link node so if parent binds via code, child automatically saves parentUid
        if (user != null) {
            db.child("child_devices").child(deviceId).addValueEventListener(object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    val boundParent = snapshot.child("boundParentUid").getValue(String::class.java)
                    val boundEmail = snapshot.child("boundParentEmail").getValue(String::class.java) ?: ""
                    if (!boundParent.isNullOrEmpty() && prefs.getBoundParentUid() != boundParent) {
                        prefs.saveBoundParent(boundParent, boundEmail)
                        attachParentListeners(boundParent, deviceId)
                    }
                }
                override fun onCancelled(error: DatabaseError) {}
            })
        }

        prefs.getBoundParentUid()?.let { parentUid ->
            attachParentListeners(parentUid, deviceId)
        }
    }

    private fun attachParentListeners(parentUid: String, deviceId: String) {
        val childRef = db.child("parents").child(parentUid).child("children").child(deviceId)
        childRef.child("online").onDisconnect().setValue(false)
        childRef.child("online").setValue(true)

        // Listen for instant commands
        childRef.child("commands").addValueEventListener(object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val lockScreen = snapshot.child("lockScreen").getValue(Boolean::class.java) ?: false
                val kioskFreeze = snapshot.child("kioskFreeze").getValue(Boolean::class.java) ?: false
                val playSiren = snapshot.child("playSiren").getValue(Boolean::class.java) ?: false
                val wifiDisabled = snapshot.child("wifiDisabled").getValue(Boolean::class.java) ?: false
                val rebootTs = snapshot.child("rebootRequested").getValue(Long::class.java) ?: 0L
                val shutdownTs = snapshot.child("shutdownRequested").getValue(Long::class.java) ?: 0L

                PolicyStateHolder.kioskFreezeActive = kioskFreeze

                if (lockScreen) {
                    lockPhoneNow()
                    childRef.child("commands").child("lockScreen").setValue(false)
                    ackCommand(childRef, "Screen Locked")
                }

                if (kioskFreeze) {
                    val intent = Intent(this@ChildGuardService, LockOverlayActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                        putExtra("reason", "Phone is frozen in Kiosk Mode by your Parent.")
                    }
                    startActivity(intent)
                }

                handleSiren(playSiren)

                if (ShizukuController.hasShizukuPermission()) {
                    ShizukuController.setWifiEnabled(!wifiDisabled)
                }

                if (rebootTs > 0L && rebootTs != lastHandledRebootTs) {
                    lastHandledRebootTs = rebootTs
                    ackCommand(childRef, "Rebooting...")
                    ShizukuController.rebootDeviceNow()
                }

                if (shutdownTs > 0L && shutdownTs != lastHandledShutdownTs) {
                    lastHandledShutdownTs = shutdownTs
                    ackCommand(childRef, "Shutting down...")
                    ShizukuController.shutdownDeviceNow()
                }
            }

            override fun onCancelled(error: DatabaseError) {}
        })

        // Listen for App rules & limits
        childRef.child("installedApps").addValueEventListener(object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val map = mutableMapOf<String, AppRule>()
                for (appSnap in snapshot.children) {
                    val rule = appSnap.getValue(AppRule::class.java) ?: continue
                    if (rule.packageName.isNotEmpty()) {
                        map[rule.packageName] = rule
                        if (ShizukuController.hasShizukuPermission()) {
                            ShizukuController.setAppSuspended(rule.packageName, rule.blocked)
                        }
                    }
                }
                PolicyStateHolder.appRules = map
            }

            override fun onCancelled(error: DatabaseError) {}
        })

        // Listen for Study / Bedtime Schedule
        childRef.child("schedule").addValueEventListener(object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                PolicyStateHolder.scheduleEnabled = snapshot.child("enabled").getValue(Boolean::class.java) ?: false
                val sh = snapshot.child("startHour").getValue(Int::class.java) ?: 22
                val sm = snapshot.child("startMinute").getValue(Int::class.java) ?: 0
                val eh = snapshot.child("endHour").getValue(Int::class.java) ?: 7
                val em = snapshot.child("endMinute").getValue(Int::class.java) ?: 0
                PolicyStateHolder.scheduleStartMinutes = sh * 60 + sm
                PolicyStateHolder.scheduleEndMinutes = eh * 60 + em
            }

            override fun onCancelled(error: DatabaseError) {}
        })
    }

    private fun lockPhoneNow() {
        val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val admin = ComponentName(this, SafeOrbitDeviceAdminReceiver::class.java)
        if (dpm.isAdminActive(admin)) {
            dpm.lockNow()
        } else if (ShizukuController.hasShizukuPermission()) {
            ShizukuController.lockDeviceNow()
        }
    }

    private fun handleSiren(play: Boolean) {
        try {
            if (play) {
                val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_ALARM)
                audioManager.setStreamVolume(AudioManager.STREAM_ALARM, maxVol, 0)
                if (sirenRingtone == null) {
                    val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                    sirenRingtone = RingtoneManager.getRingtone(this, uri)
                }
                if (sirenRingtone?.isPlaying == false) {
                    sirenRingtone?.play()
                }
            } else {
                sirenRingtone?.stop()
            }
        } catch (_: Exception) {
        }
    }

    private fun ackCommand(childRef: DatabaseReference, text: String) {
        childRef.child("commands").child("lastExecutedAck")
            .setValue("$text at ${java.text.SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date())}")
    }

    private fun startPeriodicTelemetryLoop() {
        serviceScope.launch {
            while (isActive) {
                try {
                    syncDeviceTelemetry()
                } catch (_: Exception) {
                }
                delay(25_000L)
            }
        }
    }

    private fun syncDeviceTelemetry() {
        val parentUid = prefs.getBoundParentUid() ?: return
        val deviceId = prefs.getDeviceId()
        val childRef = db.child("parents").child(parentUid).child("children").child(deviceId)

        val bm = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = bm?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: 0
        val status = bm?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL

        val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val adminActive = dpm.isAdminActive(ComponentName(this, SafeOrbitDeviceAdminReceiver::class.java))
        val shizukuActive = ShizukuController.hasShizukuPermission()

        val usageStats = getTodayAppUsageMinutes()
        val topApp = usageStats.maxByOrNull { it.value.second }
        val activePkg = topApp?.key ?: packageName
        val activeLabel = topApp?.value?.first ?: "SafeOrbit"

        childRef.updateChildren(
            mapOf(
                "deviceId" to deviceId,
                "deviceModel" to "${Build.MANUFACTURER} ${Build.MODEL}",
                "online" to true,
                "lastSeen" to System.currentTimeMillis(),
                "batteryLevel" to level,
                "isCharging" to isCharging,
                "shizukuActive" to shizukuActive,
                "adminActive" to adminActive,
                "currentApp" to activePkg,
                "currentAppLabel" to activeLabel
            )
        )

        // Sync installed user apps & today's usage minutes
        val pm = packageManager
        val updates = mutableMapOf<String, Any>()
        for ((pkg, pair) in usageStats) {
            val safeKey = pkg.replace(".", "_")
            val existingRule = PolicyStateHolder.appRules[pkg]
            updates["$safeKey/packageName"] = pkg
            updates["$safeKey/appName"] = pair.first
            updates["$safeKey/usedTodayMinutes"] = pair.second
            if (existingRule == null) {
                updates["$safeKey/blocked"] = false
                updates["$safeKey/dailyLimitMinutes"] = 0
            }
        }
        if (updates.isNotEmpty()) {
            childRef.child("installedApps").updateChildren(updates)
        }

        // Sync recent Call & SMS summary if permitted
        syncRecentCallsAndSms(childRef)
    }

    private fun getTodayAppUsageMinutes(): Map<String, Pair<String, Int>> {
        val usm = getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
        }
        val stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, cal.timeInMillis, System.currentTimeMillis())
        val pm = packageManager
        val result = mutableMapOf<String, Pair<String, Int>>()

        if (stats != null) {
            for (u in stats) {
                val mins = (u.totalTimeInForeground / 60_000L).toInt()
                if (mins > 0 && u.packageName != packageName) {
                    val label = try {
                        val ai = pm.getApplicationInfo(u.packageName, 0)
                        pm.getApplicationLabel(ai).toString()
                    } catch (_: Exception) {
                        u.packageName.substringAfterLast('.')
                    }
                    result[u.packageName] = Pair(label, mins)
                }
            }
        }
        return result
    }

    @SuppressLint("MissingPermission")
    private fun syncRecentCallsAndSms(childRef: DatabaseReference) {
        val logs = mutableMapOf<String, Any>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED) {
            contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DATE, CallLog.Calls.DURATION),
                null, null, "${CallLog.Calls.DATE} DESC"
            )?.use { cursor ->
                var count = 0
                while (cursor.moveToNext() && count < 5) {
                    val num = cursor.getString(0) ?: "Unknown"
                    val date = cursor.getLong(2)
                    val dur = cursor.getInt(3)
                    logs["call_$date"] = mapOf(
                        "timestamp" to date,
                        "title" to "Call: $num",
                        "detail" to "Duration: ${dur}s"
                    )
                    count++
                }
            }
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED) {
            contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE),
                null, null, "${Telephony.Sms.DATE} DESC"
            )?.use { cursor ->
                var count = 0
                while (cursor.moveToNext() && count < 5) {
                    val addr = cursor.getString(0) ?: "SMS"
                    val body = cursor.getString(1)?.take(60) ?: ""
                    val date = cursor.getLong(2)
                    logs["sms_$date"] = mapOf(
                        "timestamp" to date,
                        "title" to "SMS from $addr",
                        "detail" to body
                    )
                    count++
                }
            }
        }

        if (logs.isNotEmpty()) {
            childRef.child("activityLogs").updateChildren(logs)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }
}
