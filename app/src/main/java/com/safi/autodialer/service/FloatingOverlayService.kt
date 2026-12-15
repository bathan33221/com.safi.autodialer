package com.safi.autodialer.service

import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class FloatingOverlayService : Service() {

    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var statusListener: ((RunnerStatus) -> Unit)? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        showOverlay()
    }

    private fun showOverlay() {
        val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 36
            y = 200
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 20, 24, 20)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0F172A"))
                cornerRadius = 28f
                setStroke(3, Color.parseColor("#10B981"))
            }
        }

        val tvHeader = TextView(this).apply {
            text = "SAFI AUTO DIALER"
            setTextColor(Color.parseColor("#10B981"))
            textSize = 12f
        }
        val tvQueue = TextView(this).apply {
            text = "Queue: 0 / 0"
            setTextColor(Color.WHITE)
            textSize = 15f
        }
        val tvCounters = TextView(this).apply {
            text = "Sent: 0 • Captcha: 0 • Skip: 0"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 11f
        }
        val tvStatus = TextView(this).apply {
            text = "Ready"
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 11f
        }

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 12, 0, 0)
        }

        val btnPauseResume = Button(this).apply {
            text = "Resume"
            setOnClickListener {
                val svc = AutoDialAccessibilityService.instance ?: return@setOnClickListener
                val st = AutoDialAccessibilityService.currentStatus.state
                if (st == RunnerState.RUNNING) svc.pauseManual() else svc.resumeLoop()
            }
        }

        val btnNext = Button(this).apply {
            text = "Next"
            setOnClickListener {
                AutoDialAccessibilityService.instance?.skipCurrentNumber()
            }
        }

        val btnStop = Button(this).apply {
            text = "Stop"
            setOnClickListener {
                AutoDialAccessibilityService.instance?.stopLoop("Stopped from floating bar")
            }
        }

        btnRow.addView(btnPauseResume)
        btnRow.addView(btnNext)
        btnRow.addView(btnStop)

        card.addView(tvHeader)
        card.addView(tvQueue)
        card.addView(tvCounters)
        card.addView(tvStatus)
        card.addView(btnRow)

        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f
        card.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initialX + (event.rawX - touchX).toInt()
                    params.y = initialY + (event.rawY - touchY).toInt()
                    windowManager?.updateViewLayout(card, params)
                    true
                }
                else -> false
            }
        }

        val renderState: (RunnerStatus) -> Unit = { st ->
            tvQueue.text = "Queue: ${st.currentIndex} / ${st.totalCount}  ${st.currentNumber}"
            tvCounters.text = "Sent: ${st.sentCount} • Captcha: ${st.captchaCount} • Skip: ${st.skippedCount}"
            tvStatus.text = st.message

            when (st.state) {
                RunnerState.PAUSED_CAPTCHA -> {
                    tvHeader.text = "⚠️ CAPTCHA PAUSED — SOLVE & RESUME"
                    tvHeader.setTextColor(Color.parseColor("#F59E0B"))
                    btnPauseResume.text = "Resume"
                }
                RunnerState.RUNNING -> {
                    tvHeader.text = "▶ RUNNING"
                    tvHeader.setTextColor(Color.parseColor("#10B981"))
                    btnPauseResume.text = "Pause"
                }
                RunnerState.PAUSED_MANUAL -> {
                    tvHeader.text = "⏸ PAUSED"
                    tvHeader.setTextColor(Color.parseColor("#38BDF8"))
                    btnPauseResume.text = "Resume"
                }
                RunnerState.COMPLETED -> {
                    tvHeader.text = "✅ COMPLETED"
                    tvHeader.setTextColor(Color.parseColor("#10B981"))
                    btnPauseResume.text = "Resume"
                }
                RunnerState.IDLE -> {
                    tvHeader.text = "⏹ IDLE"
                    tvHeader.setTextColor(Color.parseColor("#94A3B8"))
                    btnPauseResume.text = "Resume"
                }
            }
        }

        statusListener = renderState
        AutoDialAccessibilityService.addStatusListener(renderState)
        mainHandler.post { renderState(AutoDialAccessibilityService.currentStatus) }

        overlayView = card
        windowManager?.addView(card, params)
    }

    override fun onDestroy() {
        statusListener?.let { AutoDialAccessibilityService.removeStatusListener(it) }
        overlayView?.let { windowManager?.removeView(it) }
        overlayView = null
        super.onDestroy()
    }
}
