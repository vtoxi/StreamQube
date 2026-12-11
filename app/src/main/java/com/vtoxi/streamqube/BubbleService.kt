package com.vtoxi.streamqube

import android.animation.ValueAnimator
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.ImageView
import kotlin.math.abs

/** The always-on floating button. */
class BubbleService : Service() {
    private var bubble: View? = null

    companion object {
        var running = false
            private set
    }

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(2, notification(this, "StreamQube bubble is on", "Copy a link, then tap the bubble"))
        if (bubble == null) bubble = addBubble(this, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY) {}
        running = true
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        bubble?.let { getSystemService(WindowManager::class.java).removeView(it) }
        bubble = null
    }
}

/** Puts the draggable download button on screen; tapping it opens the download panel. */
fun addBubble(context: Context, windowType: Int, onTap: () -> Unit): View {
    val windows = context.getSystemService(WindowManager::class.java)
    val density = context.resources.displayMetrics.density
    val size = (56 * density).toInt()
    val params = WindowManager.LayoutParams(
        size, size, windowType, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.START; y = 400 }
    val view = ImageView(context).apply {
        setImageResource(R.drawable.bubble)
        contentDescription = "Download copied link"
        elevation = 8 * density
        outlineProvider = ViewOutlineProvider.BACKGROUND
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL }
        setOnClickListener {
            // Android only lets a focused activity read the clipboard, so hop through one
            context.startActivity(Intent(context, GrabActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            onTap()
        }
    }
    // fades while idle so it hides less of the app underneath
    val fade = Runnable { view.animate().alpha(0.55f).setDuration(300).start() }
    fun wake() {
        view.removeCallbacks(fade)
        view.animate().cancel()
        view.alpha = 1f
    }
    fun snapToEdge() {
        val width = context.resources.displayMetrics.widthPixels
        val target = if (params.x + size / 2 < width / 2) 0 else width - size
        ValueAnimator.ofInt(params.x, target).apply {
            duration = 200
            addUpdateListener {
                if (view.isAttachedToWindow) {
                    params.x = it.animatedValue as Int
                    windows.updateViewLayout(view, params)
                }
            }
            start()
        }
    }
    val slop = ViewConfiguration.get(context).scaledTouchSlop
    var downX = 0f
    var downY = 0f
    var startX = 0
    var startY = 0
    var dragged = false
    view.setOnTouchListener { v, e ->
        when (e.action) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.rawX
                downY = e.rawY
                startX = params.x
                startY = params.y
                dragged = false
                wake()
                v.animate().scaleX(0.9f).scaleY(0.9f).setDuration(100).start()
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.rawX - downX
                val dy = e.rawY - downY
                if (dragged || abs(dx) > slop || abs(dy) > slop) {
                    dragged = true
                    params.x = startX + dx.toInt()
                    params.y = startY + dy.toInt()
                    windows.updateViewLayout(v, params)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                v.animate().scaleX(1f).scaleY(1f).setDuration(100).start()
                v.postDelayed(fade, 3000)
                if (dragged) snapToEdge()
                else if (e.action == MotionEvent.ACTION_UP) v.performClick()
            }
        }
        true
    }
    windows.addView(view, params)
    view.postDelayed(fade, 3000)
    return view
}
