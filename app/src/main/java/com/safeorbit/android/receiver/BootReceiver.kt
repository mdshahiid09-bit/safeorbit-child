package com.safeorbit.android.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.safeorbit.android.service.ChildGuardService
import com.safeorbit.android.service.GuardWatchdogWorker
import com.safeorbit.android.service.KeepAliveReceiver

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_LOCKED_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED ||
            action == "android.intent.action.QUICKBOOT_POWERON"
        ) {
            try {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, ChildGuardService::class.java)
                )
            } catch (_: Throwable) {}
            KeepAliveReceiver.scheduleNextHeartbeat(context)
            GuardWatchdogWorker.schedule(context)
        }
    }
}
