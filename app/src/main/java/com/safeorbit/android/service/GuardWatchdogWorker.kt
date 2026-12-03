package com.safeorbit.android.service

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.work.*
import com.google.firebase.database.FirebaseDatabase
import java.util.concurrent.TimeUnit

class GuardWatchdogWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : Worker(appContext, workerParams) {

    override fun doWork(): Result {
        try {
            FirebaseDatabase.getInstance().goOnline()
        } catch (_: Throwable) {
        }
        try {
            val intent = Intent(applicationContext, ChildGuardService::class.java)
            ContextCompat.startForegroundService(applicationContext, intent)
        } catch (_: Throwable) {
        }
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
        }
    }
}
