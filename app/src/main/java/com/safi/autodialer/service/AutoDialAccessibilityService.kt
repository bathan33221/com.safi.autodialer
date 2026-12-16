package com.safi.autodialer.service

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.graphics.Rect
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

    private val defaultProceedKeywords = listOf(
        "continue",
        "sign up",
        "signup",
        "login",
        "log in",
        "next",
        "send",
        "submit",
        "verify",
        "confirm",
        "proceed",
        "get otp",
        "send otp"
    )

    private val blockedKeywords = listOf(
        "back",
        "cancel",
        "close",
        "dismiss",
        "privacy",
        "terms",
        "cookie",
        "help",
        "support",
        "language"
    )

    private val defaultOtpTabKeywords = listOf(
        "otp",
        "one-time",
        "one time",
        "verification code",
        "verify code",
        "enter code",
        "security code",
        "resend code",
        "didn't receive",
        "did not receive",
        "6-digit",
        "4-digit"
    )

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
            findAndClickTargetButtonWithScroll(
                number = number,
                scrollAttemptsLeft = 4
            )
        }, computeDelay(config.stepDelayMs))
    }

    private fun findAndClickTargetButtonWithScroll(
        number: String,
        scrollAttemptsLeft: Int
    ) {
        if (currentStatus.state != RunnerState.RUNNING) return

        val currentRoot = rootInActiveWindow
        if (CaptchaDetector.isCaptchaPresent(currentRoot)) {
            pauseForCaptcha()
            return
        }

        val targetBtn = findMatchingProceedButton(currentRoot, config.actionButtonLabel)
        if (targetBtn != null) {
            val clickedLabel = (targetBtn.text ?: targetBtn.contentDescription ?: "Proceed")
                .toString()
                .trim()
            clickNodeSafely(targetBtn)
            sentCount++

            val maxWait = config.maxOtpWaitMs.coerceIn(1500L, 60000L)
            publishStatus(
                RunnerState.RUNNING,
                "Clicked '$clickedLabel' — waiting for OTP tab..."
            )

            waitForOtpTab(
                number = number,
                clickedLabel = clickedLabel,
                elapsedMs = 0L,
                maxWaitMs = maxWait
            )
            return
        }

        if (scrollAttemptsLeft > 0 && tryScrollDown(currentRoot)) {
            publishStatus(RunnerState.RUNNING, "Scrolling down to find button...")
            val r = Runnable {
                findAndClickTargetButtonWithScroll(
                    number = number,
                    scrollAttemptsLeft = scrollAttemptsLeft - 1
                )
            }
            stepRunnable = r
            handler.postDelayed(r, 650L)
            return
        }

        // Strict match only: do NOT click random/unrelated buttons
        pushLog(number, "✕ Target button not found")
        advanceQueueAfterStep()
    }

    private fun tryScrollDown(root: AccessibilityNodeInfo?): Boolean {
        if (root == null) return false
        val queueNodes = ArrayDeque<AccessibilityNodeInfo>()
        queueNodes.add(root)
        while (queueNodes.isNotEmpty()) {
            val current = queueNodes.removeFirst()
            if (current.isScrollable) {
                if (current.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) {
                    return true
                }
            }
            for (i in 0 until current.childCount) {
                current.getChild(i)?.let { queueNodes.add(it) }
            }
        }
        return false
    }

    private fun waitForOtpTab(
        number: String,
        clickedLabel: String,
        elapsedMs: Long,
        maxWaitMs: Long
    ) {
        if (currentStatus.state != RunnerState.RUNNING) return

        val currentRoot = rootInActiveWindow
        if (CaptchaDetector.isCaptchaPresent(currentRoot)) {
            pauseForCaptcha()
            return
        }

        if (isOtpTabVisible(currentRoot, config.otpKeywords)) {
            pushLog(number, "✓ OTP Tab ($clickedLabel)")
            if (config.autoBackAfterSubmit) {
                val steps = config.autoBackSteps.coerceIn(1, 5)
                publishStatus(RunnerState.RUNNING, "OTP tab detected! Going back ($steps step)...")
                handler.postDelayed({
                    if (currentStatus.state != RunnerState.RUNNING) return@postDelayed
                    performBackSteps(steps) {
                        if (currentStatus.state != RunnerState.RUNNING) return@performBackSteps
                        advanceQueueAfterStep()
                    }
                }, 600L)
            } else {
                advanceQueueAfterStep()
            }
            return
        }

        if (elapsedMs >= maxWaitMs) {
            pushLog(number, "⏱ No OTP tab -> Back")
            if (config.autoBackAfterSubmit) {
                val steps = config.autoBackSteps.coerceIn(1, 5)
                publishStatus(RunnerState.RUNNING, "OTP wait timeout — going back ($steps step)...")
                performBackSteps(steps) {
                    if (currentStatus.state != RunnerState.RUNNING) return@performBackSteps
                    advanceQueueAfterStep()
                }
            } else {
                advanceQueueAfterStep()
            }
            return
        }

        val pollInterval = 700L
        val remainingSec = ((maxWaitMs - elapsedMs) / 1000L).coerceAtLeast(1L)
        publishStatus(
            RunnerState.RUNNING,
            "Waiting for OTP tab (${remainingSec}s left)..."
        )

        val r = Runnable {
            waitForOtpTab(
                number = number,
                clickedLabel = clickedLabel,
                elapsedMs = elapsedMs + pollInterval,
                maxWaitMs = maxWaitMs
            )
        }
        stepRunnable = r
        handler.postDelayed(r, pollInterval)
    }

    private fun isOtpTabVisible(root: AccessibilityNodeInfo?, customOtpKeywords: String): Boolean {
        if (root == null) return false

        val customList = customOtpKeywords
            .split(",", "/", "|", ";", "\n")
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }

        val keywords = (customList + defaultOtpTabKeywords).distinct()
        var editableCount = 0
        var matchedKeyword = false

        val queueNodes = ArrayDeque<AccessibilityNodeInfo>()
        queueNodes.add(root)
        while (queueNodes.isNotEmpty()) {
            val current = queueNodes.removeFirst()
            if (current.isEditable && current.isEnabled) {
                editableCount++
            }
            val text = current.text?.toString()?.trim()?.lowercase().orEmpty()
            val desc = current.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
            val viewId = current.viewIdResourceName?.trim()?.lowercase().orEmpty()
            val combined = "$text $desc $viewId"

            if (combined.isNotBlank() && keywords.any { kw -> combined.contains(kw) }) {
                matchedKeyword = true
            }

            for (i in 0 until current.childCount) {
                current.getChild(i)?.let { queueNodes.add(it) }
            }
        }

        if (matchedKeyword) return true
        if (editableCount in 4..8) return true
        return false
    }

    private fun performBackSteps(remaining: Int, onDone: () -> Unit) {
        if (remaining <= 0) {
            onDone()
            return
        }
        if (currentStatus.state != RunnerState.RUNNING) return
        if (CaptchaDetector.isCaptchaPresent(rootInActiveWindow)) {
            pauseForCaptcha()
            return
        }
        performGlobalAction(GLOBAL_ACTION_BACK)
        val r = Runnable {
            performBackSteps(remaining - 1, onDone)
        }
        stepRunnable = r
        handler.postDelayed(r, 750L)
    }

    private fun advanceQueueAfterStep() {
        index++
        if (index >= queue.size) {
            publishStatus(RunnerState.COMPLETED, "All ${queue.size} numbers processed")
        } else {
            publishStatus(RunnerState.RUNNING, "Next: ${queue[index]}")
            scheduleNextStep(computeDelay(config.betweenNumbersDelayMs))
        }
    }

    private fun clickNodeSafely(node: AccessibilityNodeInfo) {
        if (node.isClickable) {
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            return
        }
        var parent = node.parent
        var depth = 0
        while (parent != null && depth < 4) {
            if (parent.isClickable) {
                parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                return
            }
            parent = parent.parent
            depth++
        }
        node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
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
            if (current.isEditable && current.isEnabled && isOnScreen(current)) {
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

    private fun findMatchingProceedButton(
        root: AccessibilityNodeInfo?,
        customLabelsRaw: String
    ): AccessibilityNodeInfo? {
        if (root == null) return null

        val customLabels = customLabelsRaw
            .split(",", "/", "|", ";", "\n")
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }

        val searchTargets = if (customLabels.isNotEmpty()) {
            customLabels
        } else {
            defaultProceedKeywords
        }

        val candidates = mutableListOf<AccessibilityNodeInfo>()
        val queueNodes = ArrayDeque<AccessibilityNodeInfo>()
        queueNodes.add(root)

        while (queueNodes.isNotEmpty()) {
            val current = queueNodes.removeFirst()
            val text = current.text?.toString()?.trim()?.lowercase().orEmpty()
            val desc = current.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
            val viewId = current.viewIdResourceName?.trim()?.lowercase().orEmpty()
            val combined = "$text $desc $viewId"

            val isBlocked = blockedKeywords.any { text == it || combined.contains(it) }
            val hasActionableClick = current.isClickable || current.parent?.isClickable == true

            if (!isBlocked &&
                current.isEnabled &&
                isOnScreen(current) &&
                hasActionableClick &&
                combined.isNotBlank()
            ) {
                candidates.add(current)
            }

            for (i in 0 until current.childCount) {
                current.getChild(i)?.let { queueNodes.add(it) }
            }
        }

        for (target in searchTargets) {
            val exactMatch = candidates.firstOrNull { node ->
                val t = node.text?.toString()?.trim()?.lowercase().orEmpty()
                val d = node.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
                t == target || d == target
            }
            if (exactMatch != null) return exactMatch

            val partialMatch = candidates.firstOrNull { node ->
                val t = node.text?.toString()?.trim()?.lowercase().orEmpty()
                val d = node.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
                val v = node.viewIdResourceName?.trim()?.lowercase().orEmpty()
                t.contains(target) || d.contains(target) || v.contains(target)
            }
            if (partialMatch != null) return partialMatch
        }

        // Strict: do NOT guess or click unrelated buttons when no target label matches
        return null
    }

    private fun isOnScreen(node: AccessibilityNodeInfo): Boolean {
        val rect = Rect()
        node.getBoundsInScreen(rect)
        return rect.width() > 0 && rect.height() > 0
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
