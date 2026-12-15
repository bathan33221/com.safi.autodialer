package com.safi.autodialer.service

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.safi.autodialer.automation.CaptchaDetector
import com.safi.autodialer.queue.DialConfig
import com.safi.autodialer.queue.NumberQueueManager
import kotlin.random.Random

enum class RunnerState {
    IDLE,
    RUNNING,
    PAUSED_MANUAL,
    PAUSED_CAPTCHA,
    COMPLETED
}

data class QueueLogItem(
    val number: String,
    val status: String
)

data class RunnerStatus(
    val state: RunnerState = RunnerState.IDLE,
    val currentIndex: Int = 0,
    val totalCount: Int = 0,
    val currentNumber: String = "",
    val sentCount: Int = 0,
    val captchaCount: Int = 0,
    val skippedCount: Int = 0,
    val message: String = "Ready",
    val recentLogs: List<QueueLogItem> = emptyList()
)

class AutoDialAccessibilityService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private val listeners = mutableSetOf<(RunnerStatus) -> Unit>()
    private var queue: List<String> = emptyList()
    private var index: Int = 0
    private var sentCount: Int = 0
    private var captchaCount: Int = 0
    private var skippedCount: Int = 0
    private var config: DialConfig = DialConfig()
    private var stepRunnable: Runnable? = null
    private val logs = ArrayDeque<QueueLogItem>()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        currentStatus = currentStatus.copy(message = "Accessibility Ready")
        notifyListeners()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (currentStatus.state == RunnerState.RUNNING) {
            if (CaptchaDetector.isCaptchaPresent(rootInActiveWindow)) {
                pauseForCaptcha()
            }
        }
    }

    override fun onInterrupt() {
        stopLoop("Service interrupted")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        stopLoop("Service unbound")
        instance = null
        return super.onUnbind(intent)
    }

    private fun notifyListeners() {
        val snapshot = currentStatus
        listeners.forEach { cb ->
            handler.post { cb(snapshot) }
        }
    }

    private fun pushLog(number: String, status: String) {
        if (number.isBlank()) return
        logs.addFirst(QueueLogItem(number = number, status = status))
        while (logs.size > 30) {
            logs.removeLast()
        }
    }

    private fun publishStatus(state: RunnerState, msg: String) {
        currentStatus = RunnerStatus(
            state = state,
            currentIndex = index.coerceAtMost(queue.size),
            totalCount = queue.size,
            currentNumber = queue.getOrNull(index).orEmpty(),
            sentCount = sentCount,
            captchaCount = captchaCount,
            skippedCount = skippedCount,
            message = msg,
            recentLogs = logs.toList()
        )
        NumberQueueManager.saveSession(this, queue.joinToString("\n"), index)
        notifyListeners()
    }

    fun startQueue(numbers: List<String>, dialConfig: DialConfig, startAtIndex: Int = 0) {
        cancelScheduledStep()
        queue = numbers
        config = dialConfig
        index = startAtIndex.coerceIn(0, numbers.size)
        sentCount = 0
        captchaCount = 0
        skippedCount = 0
        logs.clear()

        if (queue.isEmpty()) {
            publishStatus(RunnerState.IDLE, "No valid numbers in queue")
            return
        }

        if (index >= queue.size) {
            publishStatus(RunnerState.COMPLETED, "All ${queue.size} numbers already completed")
            return
        }

        publishStatus(RunnerState.RUNNING, "Starting queue (${queue.size} numbers)...")
        scheduleNextStep(250L)
    }

    fun pauseManual() {
        cancelScheduledStep()
        publishStatus(RunnerState.PAUSED_MANUAL, "Paused — tap Resume when ready")
    }

    fun pauseForCaptcha() {
        cancelScheduledStep()
        captchaCount++
        val activeNum = queue.getOrNull(index).orEmpty()
        pushLog(activeNum, "⚠️ Captcha")
        if (config.vibrateOnCaptcha) {
            triggerCaptchaVibration()
        }
        publishStatus(
            RunnerState.PAUSED_CAPTCHA,
            "Captcha detected! Solve it & tap Resume"
        )
    }

    fun resumeLoop() {
        if (queue.isEmpty() || index >= queue.size) return
        val activeNum = queue[index]
        publishStatus(RunnerState.RUNNING, "Resumed on $activeNum")
        scheduleNextStep(350L)
    }

    fun skipCurrentNumber() {
        cancelScheduledStep()
        val skippedNum = queue.getOrNull(index).orEmpty()
        if (skippedNum.isNotEmpty()) {
            skippedCount++
            pushLog(skippedNum, "⏭ Skipped")
        }
        index++
        if (index >= queue.size) {
            publishStatus(RunnerState.COMPLETED, "Finished all ${queue.size} numbers")
            return
        }
        publishStatus(RunnerState.RUNNING, "Next: ${queue[index]}")
        scheduleNextStep(computeDelay(config.betweenNumbersDelayMs))
    }

    fun stopLoop(reason: String = "Stopped") {
        cancelScheduledStep()
        publishStatus(RunnerState.IDLE, reason)
    }

    private fun computeDelay(baseMs: Long): Long {
        val jitter = if (config.jitterMs > 0L) Random.nextLong(0L, config.jitterMs + 1L) else 0L
        return (baseMs + jitter).coerceAtLeast(250L)
    }

    private fun scheduleNextStep(delayMs: Long) {
        cancelScheduledStep()
        val r = Runnable { executeSingleNumberStep() }
        stepRunnable = r
        handler.postDelayed(r, delayMs)
    }

    private fun cancelScheduledStep() {
        stepRunnable?.let { handler.removeCallbacks(it) }
        stepRunnable = null
    }

    private fun executeSingleNumberStep() {
        if (currentStatus.state != RunnerState.RUNNING) return
        if (index >= queue.size) {
            publishStatus(RunnerState.COMPLETED, "Completed ${queue.size} numbers")
            return
        }

        val root = rootInActiveWindow
        if (CaptchaDetector.isCaptchaPresent(root)) {
            pauseForCaptcha()
            return
        }

        val number = queue[index]
        publishStatus(RunnerState.RUNNING, "Typing $number...")

        val inputNode = findPhoneInputNode(root, config.phoneFieldHint)
        if (inputNode == null) {
            pauseManual()
            publishStatus(
                RunnerState.PAUSED_MANUAL,
                "Number input box not found — open target screen & tap Resume"
            )
            return
        }

        val textBundle = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, number)
        }
        inputNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        inputNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, textBundle)

        handler.postDelayed({
            if (currentStatus.state != RunnerState.RUNNING) return@postDelayed
            val updatedRoot = rootInActiveWindow
            if (CaptchaDetector.isCaptchaPresent(updatedRoot)) {
                pauseForCaptcha()
                return@postDelayed
            }

            val actionBtn = findActionButton(updatedRoot, config.actionButtonLabel)
            if (actionBtn != null) {
                actionBtn.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                sentCount++
                pushLog(number, "✓ Sent")
            } else {
                pushLog(number, "✕ Button not found")
            }

            index++
            if (index >= queue.size) {
                publishStatus(RunnerState.COMPLETED, "All ${queue.size} numbers processed")
            } else {
                publishStatus(RunnerState.RUNNING, "Next: ${queue[index]}")
                scheduleNextStep(computeDelay(config.betweenNumbersDelayMs))
            }
        }, computeDelay(config.stepDelayMs))
    }

    private fun findPhoneInputNode(
        root: AccessibilityNodeInfo?,
        hintFilter: String
    ): AccessibilityNodeInfo? {
        if (root == null) return null
        val cleanHint = hintFilter.trim().lowercase()
        var fallbackEditable: AccessibilityNodeInfo? = null

        val queueNodes = ArrayDeque<AccessibilityNodeInfo>()
        queueNodes.add(root)
        while (queueNodes.isNotEmpty()) {
            val current = queueNodes.removeFirst()
            if (current.isEditable) {
                if (fallbackEditable == null) fallbackEditable = current
                if (cleanHint.isNotEmpty()) {
                    val text = current.text?.toString()?.lowercase().orEmpty()
                    val desc = current.contentDescription?.toString()?.lowercase().orEmpty()
                    val viewId = current.viewIdResourceName?.lowercase().orEmpty()
                    if (text.contains(cleanHint) || desc.contains(cleanHint) || viewId.contains(cleanHint)) {
                        return current
                    }
                } else {
                    return current
                }
            }
            for (i in 0 until current.childCount) {
                current.getChild(i)?.let { queueNodes.add(it) }
            }
        }
        return fallbackEditable
    }

    private fun findActionButton(
        root: AccessibilityNodeInfo?,
        labelHint: String
    ): AccessibilityNodeInfo? {
        if (root == null) return null
        val target = labelHint.trim().lowercase()
        if (target.isEmpty()) return null

        val queueNodes = ArrayDeque<AccessibilityNodeInfo>()
        queueNodes.add(root)
        while (queueNodes.isNotEmpty()) {
            val current = queueNodes.removeFirst()
            val text = current.text?.toString()?.lowercase().orEmpty()
            val desc = current.contentDescription?.toString()?.lowercase().orEmpty()
            val viewId = current.viewIdResourceName?.lowercase().orEmpty()
            if (current.isClickable &&
                (text.contains(target) || desc.contains(target) || viewId.contains(target))
            ) {
                return current
            }
            for (i in 0 until current.childCount) {
                current.getChild(i)?.let { queueNodes.add(it) }
            }
        }
        return null
    }

    @Suppress("DEPRECATION")
    private fun triggerCaptchaVibration() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator?.vibrate(
                    VibrationEffect.createWaveform(longArrayOf(0, 220, 120, 220), -1)
                )
            } else {
                val vib = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vib?.vibrate(VibrationEffect.createOneShot(320, VibrationEffect.DEFAULT_AMPLITUDE))
                } else {
                    vib?.vibrate(320)
                }
            }
        } catch (_: Exception) {
        }
    }

    companion object {
        @Volatile
        var instance: AutoDialAccessibilityService? = null
            private set

        @Volatile
        var currentStatus: RunnerStatus = RunnerStatus()
            private set

        fun addStatusListener(cb: (RunnerStatus) -> Unit) {
            instance?.listeners?.add(cb)
            cb(currentStatus)
        }

        fun removeStatusListener(cb: (RunnerStatus) -> Unit) {
            instance?.listeners?.remove(cb)
        }
    }
}
