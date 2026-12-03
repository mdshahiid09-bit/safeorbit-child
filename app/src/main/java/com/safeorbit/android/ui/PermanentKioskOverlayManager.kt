package com.safeorbit.android.ui

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import android.widget.Toast
import com.google.firebase.database.FirebaseDatabase
import com.safeorbit.android.R
import com.safeorbit.android.util.PolicyStateHolder
import com.safeorbit.android.util.SecurityPrefs

object PermanentKioskOverlayManager {

    private var overlayView: View? = null
    private var messageTextView: TextView? = null
    private var pulseAnimator: AnimatorSet? = null

    private fun dp(context: Context, value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics
        ).toInt()

    fun showOrUpdate(context: Context, customMessage: String) {
        if (!Settings.canDrawOverlays(context)) return
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

        if (overlayView != null) {
            messageTextView?.text = customMessage
            return
        }

        val root = FrameLayout(context).apply {
            isFocusable = true
            isFocusableInTouchMode = true
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    Color.parseColor("#050811"),
                    Color.parseColor("#0B1226"),
                    Color.parseColor("#050811")
                )
            )
            setPadding(dp(context, 22), dp(context, 42), dp(context, 22), dp(context, 28))
        }

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        val clockView = TextClock(context).apply {
            format12Hour = "hh:mm a"
            format24Hour = "HH:mm"
            setTextColor(Color.WHITE)
            textSize = 36f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            letterSpacing = 0.04f
        }

        val dateView = TextClock(context).apply {
            format12Hour = "EEEE, dd MMM"
            format24Hour = "EEEE, dd MMM"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, dp(context, 2), 0, 0)
        }

        val topSpacer = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(1, 0, 1f)
        }

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(context, 28).toFloat()
                setColor(Color.parseColor("#CC0F172A"))
                setStroke(dp(context, 1), Color.parseColor("#66EF4444"))
            }
            setPadding(dp(context, 24), dp(context, 26), dp(context, 24), dp(context, 26))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            elevation = dp(context, 16).toFloat()
        }

        val badge = TextView(context).apply {
            text = "●  SAFEORBIT KIOSK SHIELD"
            setTextColor(Color.parseColor("#FCA5A5"))
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.1f
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(context, 999).toFloat()
                setColor(Color.parseColor("#26EF4444"))
                setStroke(dp(context, 1), Color.parseColor("#73EF4444"))
            }
            setPadding(dp(context, 14), dp(context, 6), dp(context, 14), dp(context, 6))
        }

        val logoFrame = FrameLayout(context).apply {
            val size = dp(context, 112)
            layoutParams = LinearLayout.LayoutParams(size, size).apply {
                topMargin = dp(context, 20)
                bottomMargin = dp(context, 18)
            }
        }

        val haloView = View(context).apply {
            val haloSize = dp(context, 108)
            layoutParams = FrameLayout.LayoutParams(haloSize, haloSize, Gravity.CENTER)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#33EF4444"))
            }
        }

        val logoCard = FrameLayout(context).apply {
            val boxSize = dp(context, 82)
            layoutParams = FrameLayout.LayoutParams(boxSize, boxSize, Gravity.CENTER)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(context, 22).toFloat()
                setColor(Color.parseColor("#111C36"))
                setStroke(dp(context, 2), Color.parseColor("#99EF4444"))
            }
        }

        val logoImg = ImageView(context).apply {
            val imgSize = dp(context, 56)
            layoutParams = FrameLayout.LayoutParams(imgSize, imgSize, Gravity.CENTER)
            setImageResource(R.drawable.app_logo)
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        logoCard.addView(logoImg)
        logoFrame.addView(haloView)
        logoFrame.addView(logoCard)

        val title = TextView(context).apply {
            text = "Device Frozen by Parent"
            setTextColor(Color.WHITE)
            textSize = 23f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(context, 12))
        }

        val msgBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(context, 16).toFloat()
                setColor(Color.parseColor("#80060B19"))
                setStroke(dp(context, 1), Color.parseColor("#2994A3B8"))
            }
            setPadding(dp(context, 16), dp(context, 14), dp(context, 16), dp(context, 14))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(context, 22)
            }
        }

        val msgView = TextView(context).apply {
            text = customMessage
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 15f
            gravity = Gravity.CENTER
            setLineSpacing(dp(context, 4).toFloat(), 1f)
        }
        messageTextView = msgView
        msgBox.addView(msgView)

        val sosBtn = Button(context).apply {
            text = "Send Urgent SOS / Call Request"
            isAllCaps = false
            setTextColor(Color.WHITE)
            textSize = 14.5f
            typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.parseColor("#DC2626"), Color.parseColor("#EA580C"))
            ).apply {
                cornerRadius = dp(context, 16).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(context, 50)
            )
            setOnClickListener { btn ->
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
                    (btn as Button).text = "✓  Urgent SOS Sent to Parent"
                    btn.isEnabled = false
                    btn.alpha = 0.8f
                    Toast.makeText(context, "Alert sent to Parent!", Toast.LENGTH_SHORT).show()
                }
            }
        }

        card.addView(badge)
        card.addView(logoFrame)
        card.addView(title)
        card.addView(msgBox)
        card.addView(sosBtn)

        val bottomSpacer = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(1, 0, 1f)
        }

        val footer = TextView(context).apply {
            text = "Protected by SafeOrbit • Unlocks when Parent disables Kiosk Freeze"
            setTextColor(Color.parseColor("#64748B"))
            textSize = 12f
            gravity = Gravity.CENTER
        }

        container.addView(clockView)
        container.addView(dateView)
        container.addView(topSpacer)
        container.addView(card)
        container.addView(bottomSpacer)
        container.addView(footer)
        root.addView(container)

        card.alpha = 0f
        card.scaleX = 0.94f
        card.scaleY = 0.94f
        card.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(280L)
            .setInterpolator(AccelerateDecelerateInterpolator())
            .start()

        val sx = ObjectAnimator.ofFloat(haloView, View.SCALE_X, 0.92f, 1.14f).apply {
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            duration = 1600L
        }
        val sy = ObjectAnimator.ofFloat(haloView, View.SCALE_Y, 0.92f, 1.14f).apply {
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            duration = 1600L
        }
        val alphaAnim = ObjectAnimator.ofFloat(haloView, View.ALPHA, 0.35f, 0.95f).apply {
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            duration = 1600L
        }
        pulseAnimator = AnimatorSet().apply {
            playTogether(sx, sy, alphaAnim)
            start()
        }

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
            wm.addView(root, params)
            overlayView = root
        } catch (_: Throwable) {
            pulseAnimator?.cancel()
            pulseAnimator = null
        }
    }

    fun hide(context: Context) {
        pulseAnimator?.cancel()
        pulseAnimator = null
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
