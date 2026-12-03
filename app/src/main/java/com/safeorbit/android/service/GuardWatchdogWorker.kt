package com.safeorbit.android.service

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ServerValue
import com.safeorbit.android.util.SecurityPrefs
import java.util.concurrent.TimeUnit

class GuardWatchdogWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : Worker(appContext, workerParams) {

    override fun doWork(): Result {
        try {
            PersistenceEnforcer.enforceAlwaysOnline(applicationContext)
            val db = FirebaseDatabase.getInstance()
            db.goOnline()
            val prefs = SecurityPrefs(applicationContext)
            val parentUid = prefs.getBoundParentUid()
            if (!parentUid.isNullOrEmpty()) {
                db.reference
                    .child("parents").child(parentUid)
                    .child("children").child(prefs.getDeviceId())
                    .updateChildren(
                        mapOf(
                            "online" to true,
                            "lastSeen" to ServerValue.TIMESTAMP
                        )
                    )
            }
        } catch (_: Throwable) {
        }
        try {
            val intent = Intent(applicationContext, ChildGuardService::class.java)
            ContextCompat.startForegroundService(applicationContext, intent)
        } catch (_: Throwable) {
        }
        KeepAliveReceiver.scheduleNextHeartbeat(applicationContext)
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "safeorbit_permanent_watchdog"

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<GuardWatchdogWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.NONE)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
            KeepAliveReceiver.scheduleNextHeartbeat(context)
        }
    }
}
