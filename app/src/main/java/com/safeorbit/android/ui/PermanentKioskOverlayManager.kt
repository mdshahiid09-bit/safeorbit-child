package com.safeorbit.android.ui

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.firebase.database.FirebaseDatabase
import com.safeorbit.android.util.PolicyStateHolder
import com.safeorbit.android.util.SecurityPrefs

object PermanentKioskOverlayManager {

    private var overlayView: View? = null
    private var messageTextView: TextView? = null

    fun showOrUpdate(context: Context, customMessage: String) {
        if (!Settings.canDrawOverlays(context)) return
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

        if (overlayView != null) {
            messageTextView?.text = customMessage
            return
        }

        val layout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#0B111A"))
            setPadding(64, 64, 64, 64)
            isFocusable = true
            isFocusableInTouchMode = true
        }

        val badge = TextView(context).apply {
            text = "🔒 SAFEORBIT KIOSK SHIELD"
            setTextColor(Color.parseColor("#7AD0FF"))
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }

        val title = TextView(context).apply {
            text = "Device Frozen by Parent"
            setTextColor(Color.WHITE)
            textSize = 26f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(0, 28, 0, 20)
        }

        val msgView = TextView(context).apply {
            text = customMessage
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 16f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 48)
        }
        messageTextView = msgView

        val sosBtn = Button(context).apply {
            text = "Send Urgent SOS / Call Request to Parent"
            setBackgroundColor(Color.parseColor("#DC2626"))
            setTextColor(Color.WHITE)
            setPadding(36, 24, 36, 24)
            setOnClickListener {
                val prefs = SecurityPrefs(context)
                val parentUid = prefs.getBoundParentUid()
                if (!parentUid.isNullOrEmpty()) {
                    FirebaseDatabase.getInstance().reference
                        .child("parents").child(parentUid)
                        .child("children").child(prefs.getDeviceId())
                        .child("activityLogs").push().setValue(
                            mapOf(
                                "timestamp" to System.currentTimeMillis(),
                                "title" to "SOS Request from Kiosk Lock",
                                "detail" to "Child tapped SOS button while Kiosk Freeze was active."
                            )
                        )
                    Toast.makeText(context, "Alert sent to Parent!", Toast.LENGTH_SHORT).show()
                }
            }
        }

        layout.addView(badge)
        layout.addView(title)
        layout.addView(msgView)
        layout.addView(sosBtn)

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
                    WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD or
                    WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED,
            PixelFormat.OPAQUE
        ).apply {
            gravity = Gravity.CENTER
        }

        try {
            wm.addView(layout, params)
            overlayView = layout
        } catch (_: Throwable) {
        }
    }

    fun hide(context: Context) {
        val view = overlayView ?: return
        try {
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            wm.removeView(view)
        } catch (_: Throwable) {
        } finally {
            overlayView = null
            messageTextView = null
        }
    }

    fun syncWithPolicy(context: Context) {
        if (PolicyStateHolder.kioskFreezeActive) {
            showOrUpdate(context, PolicyStateHolder.kioskMessage)
        } else {
            hide(context)
        }
    }
}
