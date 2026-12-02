package com.safeorbit.android.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.safeorbit.android.service.ChildGuardService

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED ||
            intent.action == Intent.ACTION_LOCKED_BOOT_COMPLETED
        ) {
            val serviceIntent = Intent(context, ChildGuardService::class.java)
            ContextCompat.startForegroundService(context, serviceIntent)
        }
    }
}
