package com.safeorbit.android.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

class KeepAliveReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val serviceIntent = Intent(context, ChildGuardService::class.java)
        try {
            ContextCompat.startForegroundService(context, serviceIntent)
        } catch (_: Throwable) {
            try {
                context.startService(serviceIntent)
            } catch (_: Throwable) {
            }
        }
        GuardWatchdogWorker.schedule(context)
    }
}
