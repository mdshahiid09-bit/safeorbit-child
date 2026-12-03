package com.safeorbit.android.viewmodel

import android.app.Application
import android.app.AppOpsManager
import android.app.admin.DevicePolicyManager
import android.app.usage.UsageStatsManager
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.Process
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.AndroidViewModel
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.database.*
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.safeorbit.android.admin.SafeOrbitDeviceAdminReceiver
import com.safeorbit.android.shizuku.ShizukuController
import com.safeorbit.android.util.SecurityPrefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Calendar

data class MaintenanceState(
    val enabled: Boolean = false,
    val title: String = "System Maintenance",
    val message: String = "SafeOrbit is currently undergoing scheduled maintenance. Please check back shortly."
)

data class AppUsageItem(
    val packageName: String,
    val appName: String,
    val minutesToday: Int
)

data class PermissionStatusModel(
    val shizukuRunning: Boolean = false,
    val shizukuGranted: Boolean = false,
    val deviceAdmin: Boolean = false,
    val usageStats: Boolean = false,
    val overlay: Boolean = false,
    val accessibility: Boolean = false,
    val notificationListener: Boolean = false
)

class ChildViewModel(application: Application) : AndroidViewModel(application) {

    private val context = application.applicationContext
    val prefs = SecurityPrefs(context)
    private val auth = FirebaseAuth.getInstance()
    private val db = FirebaseDatabase.getInstance().reference

    private val _currentUser = MutableStateFlow<FirebaseUser?>(auth.currentUser)
    val currentUser: StateFlow<FirebaseUser?> = _currentUser.asStateFlow()

    private val _maintenanceState = MutableStateFlow(MaintenanceState())
    val maintenanceState: StateFlow<MaintenanceState> = _maintenanceState.asStateFlow()

    private val _pairingCode = MutableStateFlow(prefs.getOrCreatePairingCode())
    val pairingCode: StateFlow<String> = _pairingCode.asStateFlow()

    private val _isCodeVisible = MutableStateFlow(false)
    val isCodeVisible: StateFlow<Boolean> = _isCodeVisible.asStateFlow()

    private val _boundParentEmail = MutableStateFlow(prefs.getBoundParentEmail())
    val boundParentEmail: StateFlow<String?> = _boundParentEmail.asStateFlow()

    private val _permissions = MutableStateFlow(PermissionStatusModel())
    val permissions: StateFlow<PermissionStatusModel> = _permissions.asStateFlow()

    private val _usageList = MutableStateFlow<List<AppUsageItem>>(emptyList())
    val usageList: StateFlow<List<AppUsageItem>> = _usageList.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    init {
        observeMaintenanceMode()
        auth.addAuthStateListener { firebaseAuth ->
            val user = firebaseAuth.currentUser
            _currentUser.value = user
            if (user != null) {
                registerChildPairingNode(user)
            }
        }
        auth.currentUser?.let { registerChildPairingNode(it) }
        refreshAllStates()
    }

    private fun observeMaintenanceMode() {
        db.child("app_config").child("maintenance").addValueEventListener(object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val enabled = snapshot.child("enabled").getValue(Boolean::class.java) ?: false
                val title = snapshot.child("title").getValue(String::class.java) ?: "System Maintenance"
                val message = snapshot.child("message").getValue(String::class.java)
                    ?: "SafeOrbit is temporarily under maintenance by Admin. Please wait."
                _maintenanceState.value = MaintenanceState(enabled, title, message)
            }

            override fun onCancelled(error: DatabaseError) {}
        })
    }

    private fun registerChildPairingNode(user: FirebaseUser) {
        val rawCode = prefs.getRawPairingCode()
        val deviceId = prefs.getDeviceId()
        val encryptedPayload = prefs.getEncryptedPairingPayload(user.uid, user.email ?: "")

        db.child("child_pairing_codes").child(rawCode).setValue(
            mapOf(
                "codeHash" to prefs.sha256(rawCode),
                "deviceId" to deviceId,
                "childUid" to user.uid,
                "childName" to (user.displayName ?: "Child"),
                "childEmail" to (user.email ?: ""),
                "deviceModel" to "${Build.MANUFACTURER} ${Build.MODEL}",
                        "createdAt" to System.currentTimeMillis(),
                        "expiresAt" to (System.currentTimeMillis() + 5 * 60 * 1000L),
                        "used" to false,
                "encryptedPayload" to encryptedPayload,
                "updatedAt" to ServerValue.TIMESTAMP
            )
        )

        db.child("child_devices").child(deviceId).addValueEventListener(object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val parentUid = snapshot.child("boundParentUid").getValue(String::class.java)
                val parentEmail = snapshot.child("boundParentEmail").getValue(String::class.java) ?: "Connected Parent"
                if (!parentUid.isNullOrEmpty()) {
                    prefs.saveBoundParent(parentUid, parentEmail)
                    _boundParentEmail.value = parentEmail
                }
            }

            override fun onCancelled(error: DatabaseError) {}
        })
    }

    fun toggleCodeVisibility() {
        _isCodeVisible.value = !_isCodeVisible.value
    }

    fun generateQrBitmap(size: Int = 520): Bitmap {
        val user = auth.currentUser
        val payload = prefs.getEncryptedPairingPayload(user?.uid ?: "guest", user?.email ?: "")
        val matrix = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, size, size)
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.RGB_565)
        for (x in 0 until size) {
            for (y in 0 until size) {
                bmp.setPixel(x, y, if (matrix[x, y]) Color.BLACK else Color.WHITE)
            }
        }
        return bmp
    }

    fun refreshAllStates() {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val adminActive = dpm.isAdminActive(ComponentName(context, SafeOrbitDeviceAdminReceiver::class.java))

        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = appOps.unsafeCheckOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS,
            Process.myUid(),
            context.packageName
        )
        val usageGranted = mode == AppOpsManager.MODE_ALLOWED
        val overlayGranted = Settings.canDrawOverlays(context)
        val enabledListeners = NotificationManagerCompat.getEnabledListenerPackages(context)
        val notifListenerGranted = enabledListeners.contains(context.packageName)

        val enabledServices = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: ""
        val accessibilityGranted = enabledServices.contains(context.packageName)

        _permissions.value = PermissionStatusModel(
            shizukuRunning = ShizukuController.isShizukuAvailable(),
            shizukuGranted = ShizukuController.hasShizukuPermission(),
            deviceAdmin = adminActive,
            usageStats = usageGranted,
            overlay = overlayGranted,
            accessibility = accessibilityGranted,
            notificationListener = notifListenerGranted
        )

        if (usageGranted) {
            loadTodayUsage()
        }
    }

    private fun loadTodayUsage() {
        val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
        }
        val stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, cal.timeInMillis, System.currentTimeMillis())
        val pm = context.packageManager
        val list = mutableListOf<AppUsageItem>()
        if (stats != null) {
            for (s in stats) {
                val mins = (s.totalTimeInForeground / 60_000L).toInt()
                if (mins > 0 && s.packageName != context.packageName) {
                    val name = try {
                        pm.getApplicationLabel(pm.getApplicationInfo(s.packageName, 0)).toString()
                    } catch (_: Exception) {
                        s.packageName.substringAfterLast('.')
                    }
                    list.add(AppUsageItem(s.packageName, name, mins))
                }
            }
        }
        _usageList.value = list.sortedByDescending { it.minutesToday }
    }

    fun runShizukuAutoGrant() {
        if (!ShizukuController.hasShizukuPermission()) {
            ShizukuController.requestShizukuPermission()
            _statusMessage.value = "Requesting Shizuku permission..."
            return
        }
        val granted = ShizukuController.autoGrantAllAppPermissions(context)
        refreshAllStates()
        _statusMessage.value = "Shizuku auto-configured ${granted.size} system policies!"
    }

    fun sendSosAlert() {
        val parentUid = prefs.getBoundParentUid()
        if (parentUid.isNullOrEmpty()) {
            _statusMessage.value = "Bind with Parent first to send SOS alerts."
            return
        }
        val deviceId = prefs.getDeviceId()
        db.child("parents").child(parentUid).child("children").child(deviceId)
            .child("activityLogs").push().setValue(
                mapOf(
                    "timestamp" to System.currentTimeMillis(),
                    "title" to "SOS EMERGENCY ALERT!",
                    "detail" to "Child triggered urgent SOS alert from SafeOrbit app!"
                )
            ).addOnSuccessListener {
                _statusMessage.value = "SOS Emergency Alert sent to Parent!"
            }
    }

    fun clearStatusMessage() {
        _statusMessage.value = null
    }

    fun signOut() {
        auth.signOut()
    }
}
