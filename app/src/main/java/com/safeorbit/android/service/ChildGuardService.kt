package com.safeorbit.android.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.app.admin.DevicePolicyManager
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.Geocoder
import android.location.Location
import android.media.AudioManager
import java.io.File
import android.util.Base64
import android.media.MediaRecorder
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.net.NetworkRequest
import android.net.Network
import android.net.ConnectivityManager
import android.app.PendingIntent
import android.app.AlarmManager
import android.os.Looper
import android.os.PowerManager
import android.provider.CallLog
import android.provider.Settings
import android.provider.Telephony
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.location.*
import com.google.firebase.database.*
import com.safeorbit.android.admin.SafeOrbitDeviceAdminReceiver
import com.safeorbit.android.shizuku.ShizukuController
import com.safeorbit.android.ui.InstantPopupManager
import com.safeorbit.android.ui.LockOverlayActivity
import com.safeorbit.android.ui.PermanentKioskOverlayManager
import com.safeorbit.android.util.AppRule
import com.safeorbit.android.util.PolicyStateHolder
import com.safeorbit.android.util.SecurityPrefs
import kotlinx.coroutines.*
import java.util.*

class ChildGuardService : Service() {

    companion object {
        @Volatile
        var isRunning: Boolean = false
    }

    private var cpuWakeLock: PowerManager.WakeLock? = null

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var prefs: SecurityPrefs
    private val db = FirebaseDatabase.getInstance().reference
    private lateinit var fusedLocationClient: FusedLocationProviderClient
    private var sirenRingtone: Ringtone? = null
    private var strobeJob: Job? = null

    private var lastHandledRebootTs = 0L
    private var lastHandledShutdownTs = 0L
    private var lastHandledUnlockTs = 0L
    private var lastHandledPinTs = 0L
    private var lastHandledAppActionTs = 0L
    private var lastHandledGpsRefreshTs = 0L
    private var lastHandledSnapshotTs = 0L
    private var lastHandledAudioTs = 0L
    private var lastHandledWifiTs = 0L
    private var lastHandledDataTs = 0L
    private var audioRecordJob: Job? = null
    private var lastHandledBrightnessTs = 0L
    private var lastHandledSilentToRingTs = 0L
    private var lastHandledPopupTs = 0L

    private var lastWifiDisabled: Boolean? = null
    private var lastMobileDataDisabled: Boolean? = null
    private var lastMediaMuted: Boolean? = null
    private var lastDndEnabled: Boolean? = null
    private var lastPrivateDnsBlocked: Boolean? = null
    private var lastFlashlightMode: String? = null

    private var attachedParentUid: String? = null
    private var locationStarted = false
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private val airplaneModeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != Intent.ACTION_AIRPLANE_MODE_CHANGED) return
            if (!PolicyStateHolder.airplaneAntiTamperEnabled) return
            val isOn = Settings.Global.getInt(contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0
            if (isOn) {
                serviceScope.launch {
                    if (ShizukuController.hasShizukuPermission()) {
                        ShizukuController.disableAirplaneMode()
                        val parentUid = prefs.getBoundParentUid() ?: return@launch
                        val deviceId = prefs.getDeviceId()
                        val childRef = db.child("parents").child(parentUid).child("children").child(deviceId)
                        ackCommand(childRef, "Airplane Mode Blocked")
                        childRef.child("activityLogs").push().setValue(
                            mapOf(
                                "timestamp" to System.currentTimeMillis(),
                                "title" to "Tamper Alert: Airplane Mode",
                                "detail" to "Child turned Airplane Mode ON; SafeOrbit disabled it automatically."
                            )
                        )
                    }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefs = SecurityPrefs(this)
        fusedLocationClient = LocationServices.getFusedLocationProviderClient(this)
        isRunning = true
        acquireCpuWakeLock()
        startForegroundNotification()
        try {
            ContextCompat.registerReceiver(
                this,
                airplaneModeReceiver,
                IntentFilter(Intent.ACTION_AIRPLANE_MODE_CHANGED),
                ContextCompat.RECEIVER_EXPORTED
            )
        } catch (_: Throwable) {
        }
        ensureLocationUpdatesStarted()
        watchBindingAndAttachListeners()
        GuardWatchdogWorker.schedule(this)
        registerNetworkReconnectCallback()
        startPeriodicTelemetryLoop()
    }

    private fun startForegroundNotification() {
        val channelId = "safeorbit_silent_guard_v2"
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try { nm.deleteNotificationChannel("safeorbit_guard_channel") } catch (_: Throwable) {}
            val channel = NotificationChannel(
                channelId,
                "System Sync Service",
                NotificationManager.IMPORTANCE_MIN
            ).apply {
                setShowBadge(false)
                enableLights(false)
                enableVibration(false)
                setSound(null, null)
                lockscreenVisibility = Notification.VISIBILITY_SECRET
            }
            nm.createNotificationChannel(channel)
        }
        val notification: Notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("System Service")
            .setContentText("Sync active")
            .setSmallIcon(android.R.drawable.stat_notify_sync_noanim)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setSilent(true)
            .setShowWhen(false)
            .setOngoing(true)
            .build()

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceCompat.startForeground(
                    this,
                    101,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(101, notification)
            }
        } catch (_: Throwable) {
            try {
                startForeground(101, notification)
            } catch (_: Throwable) {
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun ensureLocationUpdatesStarted(forceSingleFix: Boolean = false) {
        val hasFine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!hasFine && !hasCoarse) {
            if (ShizukuController.hasShizukuPermission()) {
                ShizukuController.autoGrantAllAppPermissions(this)
            }
            return
        }

        if (ShizukuController.hasShizukuPermission()) {
            ShizukuController.forceLocationHighAccuracy()
        }

        fusedLocationClient.lastLocation.addOnSuccessListener { loc ->
            if (loc != null) pushLocationToFirebase(loc)
        }

        if (forceSingleFix) {
            fusedLocationClient.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, null)
                .addOnSuccessListener { loc ->
                    if (loc != null) pushLocationToFirebase(loc)
                }
        }

        if (locationStarted) return
        locationStarted = true

        val req = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 15_000L)
            .setMinUpdateIntervalMillis(8_000L)
            .build()

        fusedLocationClient.requestLocationUpdates(req, object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                val loc = result.lastLocation ?: return
                pushLocationToFirebase(loc)
            }
        }, Looper.getMainLooper())
    }

    private fun pushLocationToFirebase(loc: Location) {
        val parentUid = prefs.getBoundParentUid() ?: return
        val deviceId = prefs.getDeviceId()
        val addressText = resolveAddress(loc.latitude, loc.longitude)
        db.child("parents").child(parentUid).child("children").child(deviceId).updateChildren(
            mapOf(
                "latitude" to loc.latitude,
                "longitude" to loc.longitude,
                "locationAddress" to addressText,
                "locationUpdatedAt" to System.currentTimeMillis()
            )
        )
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

    private fun watchBindingAndAttachListeners() {
        val deviceId = prefs.getDeviceId()
        db.child("child_devices").child(deviceId).addValueEventListener(object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val boundParent = snapshot.child("boundParentUid").getValue(String::class.java)
                val boundEmail = snapshot.child("boundParentEmail").getValue(String::class.java) ?: ""
                if (!boundParent.isNullOrEmpty()) {
                    prefs.saveBoundParent(boundParent, boundEmail)
                    if (attachedParentUid != boundParent) {
                        attachParentListeners(boundParent, deviceId)
                    }
                }
            }
            override fun onCancelled(error: DatabaseError) {}
        })

        prefs.getBoundParentUid()?.let { parentUid ->
            if (attachedParentUid != parentUid) {
                attachParentListeners(parentUid, deviceId)
            }
        }
    }

    private fun attachParentListeners(parentUid: String, deviceId: String) {
        attachedParentUid = parentUid
        val childRef = db.child("parents").child(parentUid).child("children").child(deviceId)

        db.child(".info/connected").addValueEventListener(object : ValueEventListener {
            override fun onDataChange(snap: DataSnapshot) {
                val connected = snap.getValue(Boolean::class.java) ?: false
                if (connected) {
                    childRef.child("online").onDisconnect().setValue(false)
                    childRef.child("lastSeen").onDisconnect().setValue(ServerValue.TIMESTAMP)
                    childRef.child("online").setValue(true)
                    childRef.child("lastSeen").setValue(ServerValue.TIMESTAMP)
                }
            }
            override fun onCancelled(error: DatabaseError) {}
        })

        childRef.child("commands").keepSynced(true)
        try { childRef.keepSynced(true) } catch (_: Throwable) {}
        childRef.child("commands").addValueEventListener(object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val lockScreen = snapshot.child("lockScreen").getValue(Boolean::class.java) ?: false
                val unlockTs = snapshot.child("unlockScreenRequested").getValue(Long::class.java) ?: 0L
                val unlockPin = snapshot.child("unlockPinValue").getValue(String::class.java) ?: ""
                val kioskFreeze = snapshot.child("kioskFreeze").getValue(Boolean::class.java) ?: false
                val kioskMsg = snapshot.child("kioskMessage").getValue(String::class.java)
                    ?: "Device is locked by your Parent. Complete your tasks to unlock."
                val playSiren = snapshot.child("playSiren").getValue(Boolean::class.java) ?: false
                val wifiDisabled = snapshot.child("wifiDisabled").getValue(Boolean::class.java) ?: false
                val mobileDataDisabled = snapshot.child("mobileDataDisabled").getValue(Boolean::class.java) ?: false
                val rebootTs = snapshot.child("rebootRequested").getValue(Long::class.java) ?: 0L
                val shutdownTs = snapshot.child("shutdownRequested").getValue(Long::class.java) ?: 0L

                val pinActionTs = snapshot.child("pinActionRequested").getValue(Long::class.java) ?: 0L
                val pinActionType = snapshot.child("pinActionType").getValue(String::class.java) ?: ""
                val newPinVal = snapshot.child("newPinValue").getValue(String::class.java) ?: ""
                val oldPinVal = snapshot.child("oldPinValue").getValue(String::class.java) ?: ""

                val appActionTs = snapshot.child("appActionRequested").getValue(Long::class.java) ?: 0L
                val appActionType = snapshot.child("appActionType").getValue(String::class.java) ?: ""
                val appActionPkg = snapshot.child("appActionPackage").getValue(String::class.java) ?: ""

                val gpsRefreshTs = snapshot.child("gpsRefreshRequested").getValue(Long::class.java) ?: 0L
                val snapshotTs = snapshot.child("snapshotRequested").getValue(Long::class.java) ?: 0L
                val audioRecordTs = snapshot.child("audioRecordRequested").getValue(Long::class.java) ?: 0L
                val audioDurationSec = (snapshot.child("audioRecordDurationSec").getValue(Int::class.java) ?: 15).coerceIn(5, 30)
                val wifiActionTs = snapshot.child("wifiActionTs").getValue(Long::class.java) ?: 0L
                val dataActionTs = snapshot.child("dataActionTs").getValue(Long::class.java) ?: 0L
                val mediaMuted = snapshot.child("mediaMuted").getValue(Boolean::class.java) ?: false
                val studyDndEnabled = snapshot.child("studyDndEnabled").getValue(Boolean::class.java) ?: false
                val brightnessLevel = snapshot.child("brightnessLevel").getValue(Int::class.java) ?: -1
                val brightnessTs = snapshot.child("brightnessRequested").getValue(Long::class.java) ?: 0L

                // v3.0 Commands
                val flashlightMode = snapshot.child("flashlightMode").getValue(String::class.java) ?: "OFF"
                val silentToRingTs = snapshot.child("silentToRingRequested").getValue(Long::class.java) ?: 0L
                val popupTs = snapshot.child("popupMessageRequested").getValue(Long::class.java) ?: 0L
                val popupText = snapshot.child("popupMessageText").getValue(String::class.java) ?: ""
                val privateDnsBlocked = snapshot.child("privateDnsBlocked").getValue(Boolean::class.java) ?: false
                val notifMirror = snapshot.child("notificationMirrorEnabled").getValue(Boolean::class.java) ?: false
                val antiTamper = snapshot.child("antiTamperEnabled").getValue(Boolean::class.java) ?: true
                val airplaneAntiTamper = snapshot.child("airplaneAntiTamperEnabled").getValue(Boolean::class.java) ?: false

                PolicyStateHolder.kioskFreezeActive = kioskFreeze
                PolicyStateHolder.kioskMessage = kioskMsg
                PolicyStateHolder.notificationMirrorEnabled = notifMirror
                PolicyStateHolder.antiTamperEnabled = antiTamper
                PolicyStateHolder.airplaneAntiTamperEnabled = airplaneAntiTamper
                PermanentKioskOverlayManager.syncWithPolicy(this@ChildGuardService)

                if (lockScreen) {
                    lockPhoneNow()
                    childRef.child("commands").child("lockScreen").setValue(false)
                    ackCommand(childRef, "Screen Locked")
                }

                if (unlockTs > 0L && unlockTs != lastHandledUnlockTs) {
                    lastHandledUnlockTs = unlockTs
                    unlockPhoneNow(unlockPin)
                    ackCommand(childRef, "Screen Unlocked")
                }

                if (kioskFreeze) {
                    val intent = Intent(this@ChildGuardService, LockOverlayActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                        putExtra("reason", kioskMsg)
                    }
                    startActivity(intent)
                    ackCommand(childRef, "Kiosk Freeze ON")
                }

                handleSiren(playSiren)

                if (lastFlashlightMode != flashlightMode) {
                    lastFlashlightMode = flashlightMode
                    handleFlashlightMode(flashlightMode, childRef)
                }

                if (silentToRingTs > 0L && silentToRingTs != lastHandledSilentToRingTs) {
                    lastHandledSilentToRingTs = silentToRingTs
                    serviceScope.launch {
                        forceRingModeNow()
                        ackCommand(childRef, "Ring Mode Full Volume ON")
                    }
                }

                if (popupTs > 0L && popupTs != lastHandledPopupTs && popupText.isNotBlank()) {
                    lastHandledPopupTs = popupTs
                    InstantPopupManager.show(this@ChildGuardService, popupText)
                    ackCommand(childRef, "Popup Delivered")
                }

                if (lastPrivateDnsBlocked != privateDnsBlocked) {
                    lastPrivateDnsBlocked = privateDnsBlocked
                    serviceScope.launch {
                        if (ShizukuController.hasShizukuPermission()) {
                            ShizukuController.setPrivateDnsFamilyBlock(privateDnsBlocked)
                            ackCommand(childRef, if (privateDnsBlocked) "Family Private DNS ON" else "Private DNS Reset")
                        } else {
                            ackCommand(childRef, "DNS Block Failed (Enable Shizuku)")
                        }
                    }
                }

                if (lastMediaMuted != mediaMuted) {
                    lastMediaMuted = mediaMuted
                    try {
                        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                        if (mediaMuted) {
                            am.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
                        } else {
                            val half = (am.getStreamMaxVolume(AudioManager.STREAM_MUSIC) / 2).coerceAtLeast(1)
                            am.setStreamVolume(AudioManager.STREAM_MUSIC, half, 0)
                        }
                    } catch (_: Throwable) {}
                    serviceScope.launch {
                        if (ShizukuController.hasShizukuPermission()) {
                            ShizukuController.setMediaMute(mediaMuted)
                        }
                        ackCommand(childRef, if (mediaMuted) "Media Muted" else "Media Unmuted")
                    }
                }

                if (lastDndEnabled != studyDndEnabled) {
                    lastDndEnabled = studyDndEnabled
                    serviceScope.launch {
                        if (ShizukuController.hasShizukuPermission()) {
                            ShizukuController.setStudyDndEnabled(studyDndEnabled)
                            ackCommand(childRef, if (studyDndEnabled) "Study DND ON" else "Study DND OFF")
                        }
                    }
                }

                if (brightnessTs > 0L && brightnessTs != lastHandledBrightnessTs && brightnessLevel >= 0) {
                    lastHandledBrightnessTs = brightnessTs
                    serviceScope.launch {
                        if (ShizukuController.hasShizukuPermission()) {
                            ShizukuController.setScreenBrightness(brightnessLevel)
                            val pct = (brightnessLevel * 100) / 255
                            ackCommand(childRef, "Brightness set to $pct%")
                        }
                    }
                }

                if (lastWifiDisabled != wifiDisabled || (wifiActionTs > 0L && wifiActionTs != lastHandledWifiTs)) {
                    lastHandledWifiTs = wifiActionTs
                    lastWifiDisabled = wifiDisabled
                    serviceScope.launch {
                        if (ShizukuController.hasShizukuPermission()) {
                            ShizukuController.setWifiEnabled(!wifiDisabled)
                            ackCommand(childRef, if (wifiDisabled) "Wi-Fi Disabled" else "Wi-Fi Enabled")
                        } else {
                            ackCommand(childRef, "Wi-Fi Failed (Enable Shizuku)")
                        }
                    }
                }

                if (lastMobileDataDisabled != mobileDataDisabled || (dataActionTs > 0L && dataActionTs != lastHandledDataTs)) {
                    lastHandledDataTs = dataActionTs
                    lastMobileDataDisabled = mobileDataDisabled
                    serviceScope.launch {
                        if (ShizukuController.hasShizukuPermission()) {
                            ShizukuController.setMobileDataEnabled(!mobileDataDisabled)
                            ackCommand(childRef, if (mobileDataDisabled) "Mobile Data Disabled" else "Mobile Data Enabled")
                        } else {
                            ackCommand(childRef, "Data Failed (Enable Shizuku)")
                        }
                    }
                }

                if (pinActionTs > 0L && pinActionTs != lastHandledPinTs) {
                    lastHandledPinTs = pinActionTs
                    serviceScope.launch {
                        when (pinActionType) {
                            "SET_DEVICE_PIN" -> {
                                val (ok, err) = ShizukuController.setDeviceLockPin(newPinVal, oldPinVal)
                                ackCommand(childRef, if (ok) "Device PIN Updated" else "PIN Error: $err")
                            }
                            "CLEAR_DEVICE_PIN" -> {
                                val (ok, err) = ShizukuController.clearDeviceLockPin(oldPinVal)
                                ackCommand(childRef, if (ok) "Device PIN Cleared" else "PIN Clear Error: $err")
                            }
                            "RESET_APP_PIN" -> {
                                if (newPinVal.isNotBlank()) prefs.setAppPin(newPinVal) else prefs.clearPin()
                                ackCommand(childRef, "SafeOrbit App PIN Reset")
                            }
                        }
                    }
                }

                if (appActionTs > 0L && appActionTs != lastHandledAppActionTs && appActionPkg.isNotBlank()) {
                    lastHandledAppActionTs = appActionTs
                    serviceScope.launch {
                        if (appActionType == "FORCE_STOP") {
                            ShizukuController.forceStopApp(appActionPkg)
                            ackCommand(childRef, "Force Stopped $appActionPkg")
                        } else if (appActionType == "UNINSTALL") {
                            ShizukuController.uninstallAppForUser(appActionPkg)
                            ackCommand(childRef, "Uninstalled $appActionPkg")
                        }
                    }
                }

                if (gpsRefreshTs > 0L && gpsRefreshTs != lastHandledGpsRefreshTs) {
                    lastHandledGpsRefreshTs = gpsRefreshTs
                    ensureLocationUpdatesStarted(forceSingleFix = true)
                    ackCommand(childRef, "Fresh GPS Requested")
                }

                if (snapshotTs > 0L && snapshotTs != lastHandledSnapshotTs) {
                    lastHandledSnapshotTs = snapshotTs
                    serviceScope.launch {
                        val b64 = ShizukuController.captureScreenBase64(this@ChildGuardService)
                        if (b64 != null) {
                            childRef.updateChildren(
                                mapOf(
                                    "lastSnapshotBase64" to b64,
                                    "lastSnapshotAt" to System.currentTimeMillis()
                                )
                            )
                            ackCommand(childRef, "Screen Snapshot Captured")
                        } else {
                            ackCommand(childRef, "Snapshot Failed (Enable Shizuku)")
                        }
                    }
                }

                if (audioRecordTs > 0L && audioRecordTs != lastHandledAudioTs) {
                    lastHandledAudioTs = audioRecordTs
                    startVoiceRecording(childRef, audioDurationSec)
                }

                if (rebootTs > 0L && rebootTs != lastHandledRebootTs) {
                    lastHandledRebootTs = rebootTs
                    ackCommand(childRef, "Rebooting...")
                    serviceScope.launch { ShizukuController.rebootDeviceNow() }
                }

                if (shutdownTs > 0L && shutdownTs != lastHandledShutdownTs) {
                    lastHandledShutdownTs = shutdownTs
                    ackCommand(childRef, "Shutting down...")
                    serviceScope.launch { ShizukuController.shutdownDeviceNow() }
                }
            }

            override fun onCancelled(error: DatabaseError) {}
        })

        childRef.child("installedApps").addValueEventListener(object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val map = mutableMapOf<String, AppRule>()
                for (appSnap in snapshot.children) {
                    val pkg = appSnap.child("packageName").getValue(String::class.java) ?: continue
                    val name = appSnap.child("appName").getValue(String::class.java) ?: pkg
                    val blocked = appSnap.child("blocked").getValue(Boolean::class.java) ?: false
                    val limit = appSnap.child("dailyLimitMinutes").getValue(Int::class.java) ?: 0
                    val used = appSnap.child("usedTodayMinutes").getValue(Int::class.java) ?: 0

                    map[pkg] = AppRule(pkg, name, blocked, limit, used)
                    if (ShizukuController.hasShizukuPermission()) {
                        serviceScope.launch { ShizukuController.setAppSuspended(pkg, blocked) }
                    }
                }
                PolicyStateHolder.appRules = map
            }

            override fun onCancelled(error: DatabaseError) {}
        })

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

    private fun findBackCameraWithFlash(): String? {
        return try {
            val cm = getSystemService(Context.CAMERA_SERVICE) as CameraManager
            cm.cameraIdList.firstOrNull { id ->
                val chars = cm.getCameraCharacteristics(id)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                hasFlash && facing == CameraCharacteristics.LENS_FACING_BACK
            } ?: cm.cameraIdList.firstOrNull { id ->
                cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun handleFlashlightMode(mode: String, childRef: DatabaseReference) {
        strobeJob?.cancel()
        strobeJob = null
        val cm = getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val camId = findBackCameraWithFlash() ?: return

        try {
            when (mode) {
                "ON" -> {
                    cm.setTorchMode(camId, true)
                    ackCommand(childRef, "Flashlight ON")
                }
                "STROBE" -> {
                    ackCommand(childRef, "Flashlight Strobe ON")
                    strobeJob = serviceScope.launch {
                        var state = false
                        while (isActive) {
                            state = !state
                            try {
                                cm.setTorchMode(camId, state)
                            } catch (_: Throwable) {
                                break
                            }
                            delay(280L)
                        }
                        try {
                            cm.setTorchMode(camId, false)
                        } catch (_: Throwable) {}
                    }
                }
                else -> {
                    cm.setTorchMode(camId, false)
                    ackCommand(childRef, "Flashlight OFF")
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun forceRingModeNow() {
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.ringerMode = AudioManager.RINGER_MODE_NORMAL
            val maxRing = am.getStreamMaxVolume(AudioManager.STREAM_RING)
            val maxNotif = am.getStreamMaxVolume(AudioManager.STREAM_NOTIFICATION)
            am.setStreamVolume(AudioManager.STREAM_RING, maxRing, 0)
            am.setStreamVolume(AudioManager.STREAM_NOTIFICATION, maxNotif, 0)
        } catch (_: Throwable) {
        }
        if (ShizukuController.hasShizukuPermission()) {
            ShizukuController.forceNormalRingMode()
        }
        try {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            RingtoneManager.getRingtone(this, uri)?.play()
        } catch (_: Throwable) {
        }
    }

    private fun lockPhoneNow() {
        val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val admin = ComponentName(this, SafeOrbitDeviceAdminReceiver::class.java)
        if (dpm.isAdminActive(admin)) {
            dpm.lockNow()
        } else if (ShizukuController.hasShizukuPermission()) {
            serviceScope.launch { ShizukuController.lockDeviceNow() }
        }
    }

    @Suppress("DEPRECATION")
    private fun unlockPhoneNow(pin: String) {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            val wl = pm.newWakeLock(
                PowerManager.FULL_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE,
                "safeorbit:unlock_wakelock"
            )
            wl.acquire(5000L)
        } catch (_: Throwable) {
        }
        serviceScope.launch { ShizukuController.unlockDeviceNow(pin) }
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

    private fun startVoiceRecording(childRef: DatabaseReference, durationSec: Int) {
        audioRecordJob?.cancel()
        audioRecordJob = serviceScope.launch {
            if (ContextCompat.checkSelfPermission(this@ChildGuardService, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                if (ShizukuController.hasShizukuPermission()) {
                    ShizukuController.runShellCommand("pm grant $packageName android.permission.RECORD_AUDIO")
                }
            }
            if (ContextCompat.checkSelfPermission(this@ChildGuardService, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                ackCommand(childRef, "Mic Permission Needed on Child")
                return@launch
            }

            val outFile = File(cacheDir, "voice_clip.3gp")
            if (outFile.exists()) outFile.delete()

            var recorder: MediaRecorder? = null
            try {
                childRef.child("recordingInProgress").setValue(true)
                ackCommand(childRef, "Recording ${durationSec}s Voice...")

                recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    MediaRecorder(this@ChildGuardService)
                } else {
                    @Suppress("DEPRECATION")
                    MediaRecorder()
                }
                recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
                recorder.setOutputFormat(MediaRecorder.OutputFormat.THREE_GPP)
                recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AMR_NB)
                recorder.setAudioSamplingRate(8000)
                recorder.setAudioEncodingBitRate(12200)
                recorder.setOutputFile(outFile.absolutePath)
                recorder.prepare()
                recorder.start()

                delay(durationSec * 1000L)

                try {
                    recorder.stop()
                } catch (_: Throwable) {}
                recorder.release()
                recorder = null

                if (outFile.exists() && outFile.length() > 0L) {
                    val b64 = Base64.encodeToString(outFile.readBytes(), Base64.NO_WRAP)
                    childRef.updateChildren(
                        mapOf(
                            "lastAudioBase64" to b64,
                            "lastAudioAt" to System.currentTimeMillis(),
                            "lastAudioDurationSec" to durationSec,
                            "recordingInProgress" to false
                        )
                    )
                    ackCommand(childRef, "Voice Clip Ready (${durationSec}s)")
                } else {
                    childRef.child("recordingInProgress").setValue(false)
                    ackCommand(childRef, "Voice Recording Empty")
                }
            } catch (e: Throwable) {
                try { recorder?.release() } catch (_: Throwable) {}
                childRef.child("recordingInProgress").setValue(false)
                ackCommand(childRef, "Mic Error: ${e.localizedMessage?.take(40) ?: "Failed"}")
            } finally {
                if (outFile.exists()) outFile.delete()
            }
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
                    withContext(Dispatchers.Main) {
                        if (!locationStarted) ensureLocationUpdatesStarted()
                        PermanentKioskOverlayManager.syncWithPolicy(this@ChildGuardService)
                    }
                    val parentUid = prefs.getBoundParentUid()
                    if (!parentUid.isNullOrEmpty() && attachedParentUid != parentUid) {
                        withContext(Dispatchers.Main) {
                            attachParentListeners(parentUid, prefs.getDeviceId())
                        }
                    }
                    FirebaseDatabase.getInstance().goOnline()
                    syncDeviceTelemetry()
                } catch (_: Exception) {
                }
                delay(45_000L)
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
                "shizukuActive" to shizukuActive
            )
        )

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
        isRunning = true
        startForegroundNotification()
        acquireCpuWakeLock()
        try { FirebaseDatabase.getInstance().goOnline() } catch (_: Throwable) {}
        ensureLocationUpdatesStarted()
        watchBindingAndAttachListeners()
        KeepAliveReceiver.scheduleNextHeartbeat(applicationContext)
        GuardWatchdogWorker.schedule(applicationContext)
        return START_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        scheduleImmediateRestart()
        stopSelf(startId)
        super.onTimeout(startId, fgsType)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun registerNetworkReconnectCallback() {
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    try {
                        FirebaseDatabase.getInstance().goOnline()
                        val parentUid = prefs.getBoundParentUid() ?: return
                        val childRef = db.child("parents").child(parentUid)
                            .child("children").child(prefs.getDeviceId())
                        childRef.child("online").setValue(true)
                        childRef.child("lastSeen").setValue(System.currentTimeMillis())
                    } catch (_: Throwable) {
                    }
                }
            }
            val req = NetworkRequest.Builder().build()
            cm.registerNetworkCallback(req, callback)
            networkCallback = callback
        } catch (_: Throwable) {
        }
    }

    private fun scheduleImmediateRestart() {
        try {
            val restartIntent = Intent(applicationContext, KeepAliveReceiver::class.java).apply {
                action = "com.safeorbit.android.RESTART_GUARD"
            }
            val pending = PendingIntent.getBroadcast(
                applicationContext,
                909,
                restartIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val am = getSystemService(Context.ALARM_SERVICE) as AlarmManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && am.canScheduleExactAlarms()) {
                am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + 1500L, pending)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + 1500L, pending)
            } else {
                am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + 1500L, pending)
            }
        } catch (_: Throwable) {
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        scheduleImmediateRestart()
        super.onTaskRemoved(rootIntent)
    }

    private fun acquireCpuWakeLock() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (cpuWakeLock == null) {
                cpuWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "safeorbit:guard_cpu_lock").apply {
                    setReferenceCounted(false)
                }
            }
            if (cpuWakeLock?.isHeld == false) {
                cpuWakeLock?.acquire()
            }
        } catch (_: Throwable) {
        }
    }

    override fun onDestroy() {
        isRunning = false
        try {
            if (cpuWakeLock?.isHeld == true) cpuWakeLock?.release()
        } catch (_: Throwable) {}
        strobeJob?.cancel()
        try {
            unregisterReceiver(airplaneModeReceiver)
        } catch (_: Throwable) {
        }
        serviceScope.cancel()
        try {
            networkCallback?.let {
                val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                cm.unregisterNetworkCallback(it)
            }
        } catch (_: Throwable) {}
        if (!prefs.getBoundParentUid().isNullOrEmpty()) {
            scheduleImmediateRestart()
        }
        super.onDestroy()
    }
}
