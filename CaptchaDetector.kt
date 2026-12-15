package com.safi.autodialer.automation

import android.view.accessibility.AccessibilityNodeInfo

object CaptchaDetector {

    private val captchaKeywords = listOf(
        "captcha",
        "recaptcha",
        "hcaptcha",
        "turnstile",
        "verify you are human",
        "i'm not a robot",
        "are you a robot",
        "security verification",
        "security check",
        "select all squares",
        "complete the puzzle",
        "human verification"
    )

    fun isCaptchaPresent(root: AccessibilityNodeInfo?): Boolean {
        if (root == null) return false
        return scanNode(root)
    }

    private fun scanNode(node: AccessibilityNodeInfo): Boolean {
        val textVal = node.text?.toString()?.lowercase().orEmpty()
        val descVal = node.contentDescription?.toString()?.lowercase().orEmpty()
        val idVal = node.viewIdResourceName?.lowercase().orEmpty()
        val combined = "$textVal $descVal $idVal"

        if (captchaKeywords.any { combined.contains(it) }) {
            return true
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = scanNode(child)
            child.recycle()
            if (found) return true
        }
        return false
    }
}
