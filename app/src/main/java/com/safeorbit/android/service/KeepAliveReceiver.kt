package com.safeorbit.android.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ServerValue
import com.safeorbit.android.util.SecurityPrefs

class KeepAliveReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SafeOrbit::KeepAliveLock").apply {
            try {
                acquire(10_000L)
            } catch (_: Throwable) {
            }
        }

        try {
            PersistenceEnforcer.enforceAlwaysOnline(context)
            val prefs = SecurityPrefs(context)
            val parentUid = prefs.getBoundParentUid()
            if (!parentUid.isNullOrEmpty()) {
                val db = FirebaseDatabase.getInstance()
                db.goOnline()
                val childRef = db.reference
                    .child("parents").child(parentUid)
                    .child("children").child(prefs.getDeviceId())
                childRef.updateChildren(
                    mapOf(
                        "online" to true,
                        "lastSeen" to ServerValue.TIMESTAMP
                    )
                )
            }
        } catch (_: Throwable) {
        }

        val serviceIntent = Intent(context, ChildGuardService::class.java)
        try {
            ContextCompat.startForegroundService(context, serviceIntent)
        } catch (_: Throwable) {
            try {
                context.startService(serviceIntent)
            } catch (_: Throwable) {
            }
        }

        scheduleNextHeartbeat(context)
        GuardWatchdogWorker.schedule(context)

        try {
            if (wakeLock.isHeld) wakeLock.release()
        } catch (_: Throwable) {
        }
    }

    companion object {
        private const val HEARTBEAT_INTERVAL_MS = 2 * 60 * 1000L
        private const val REQ_HEARTBEAT = 910

        fun scheduleNextHeartbeat(context: Context) {
            try {
                val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
                val intent = Intent(context, KeepAliveReceiver::class.java).apply {
                    action = "com.safeorbit.android.HEARTBEAT_PING"
                }
                val pending = PendingIntent.getBroadcast(
                    context,
                    REQ_HEARTBEAT,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val triggerAt = SystemClock.elapsedRealtime() + HEARTBEAT_INTERVAL_MS
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !am.canScheduleExactAlarms()) {
                    am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pending)
                } else {
                    am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pending)
                }
            } catch (_: Throwable) {
            }
        }
    }
}
