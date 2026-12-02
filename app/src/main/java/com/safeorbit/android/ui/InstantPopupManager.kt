package com.safeorbit.android.ui

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.google.firebase.database.FirebaseDatabase
import com.safeorbit.android.util.SecurityPrefs
import java.text.SimpleDateFormat
import java.util.*

object InstantPopupManager {

    private var popupView: View? = null

    fun show(context: Context, message: String) {
        Handler(Looper.getMainLooper()).post {
            playChime(context)
            if (!Settings.canDrawOverlays(context)) {
                showFallbackNotification(context, message)
                return@post
            }
            dismiss(context)

            val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

            val root = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setBackgroundColor(Color.parseColor("#CC000000"))
                setPadding(56, 56, 56, 56)
            }

            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(56, 56, 56, 56)
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#131C26"))
                    cornerRadius = 48f
                    setStroke(3, Color.parseColor("#7AD0FF"))
                }
            }

            val header = TextView(context).apply {
                text = "MESSAGE FROM PARENT"
                setTextColor(Color.parseColor("#7AD0FF"))
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
            }

            val body = TextView(context).apply {
                text = message
                setTextColor(Color.WHITE)
                textSize = 20f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setPadding(0, 32, 0, 44)
            }

            val okBtn = Button(context).apply {
                text = "OK, Understood"
                setTextColor(Color.parseColor("#0A1017"))
                textSize = 16f
                typeface = Typeface.DEFAULT_BOLD
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#7AD0FF"))
                    cornerRadius = 28f
                }
                setPadding(48, 28, 48, 28)
                setOnClickListener {
                    sendReadReceipt(context, message)
                    dismiss(context)
                }
            }

            card.addView(header)
            card.addView(body)
            card.addView(okBtn)
            root.addView(card)

            val windowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                windowType,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                        WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                        WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.CENTER
            }

            try {
                wm.addView(root, params)
                popupView = root
            } catch (_: Throwable) {
                showFallbackNotification(context, message)
            }
        }
    }

    fun dismiss(context: Context) {
        val view = popupView ?: return
        try {
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            wm.removeView(view)
        } catch (_: Throwable) {
        } finally {
            popupView = null
        }
    }

    private fun playChime(context: Context) {
        try {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            RingtoneManager.getRingtone(context, uri)?.play()
        } catch (_: Throwable) {
        }
    }

    private fun sendReadReceipt(context: Context, message: String) {
        val prefs = SecurityPrefs(context)
        val parentUid = prefs.getBoundParentUid() ?: return
        val deviceId = prefs.getDeviceId()
        val timeStr = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date())
        val childRef = FirebaseDatabase.getInstance().reference
            .child("parents").child(parentUid).child("children").child(deviceId)

        childRef.child("commands").child("lastPopupAck")
            .setValue("Read at $timeStr")
        childRef.child("commands").child("lastExecutedAck")
            .setValue("Popup Read at $timeStr")
        childRef.child("activityLogs").push().setValue(
            mapOf(
                "timestamp" to System.currentTimeMillis(),
                "title" to "Popup Read Receipt",
                "detail" to "Child acknowledged: \"${message.take(60)}\" at $timeStr"
            )
        )
    }

    private fun showFallbackNotification(context: Context, message: String) {
        val channelId = "safeorbit_parent_msg"
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(channelId, "Parent Messages", NotificationManager.IMPORTANCE_HIGH)
            )
        }
        val notif = NotificationCompat.Builder(context, channelId)
            .setContentTitle("Message from Parent")
            .setContentText(message)
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()
        nm.notify(202, notif)
    }
}
