package com.safi.autodialer.queue

import android.content.Context

data class DialConfig(
    val stripCountryCode: Boolean = false,
    val countryCodeToStrip: String = "",
    val prependCountryCode: Boolean = false,
    val countryCodeToAdd: String = "",
    val actionButtonLabel: String = "Next, Login, Sign Up, Continue, Send, Submit, Verify",
    val phoneFieldHint: String = "",
    val otpKeywords: String = "otp, one-time, verification code, enter code, resend code, security code",
    val maxOtpWaitMs: Long = 12000L,
    val autoBackAfterSubmit: Boolean = true,
    val autoBackSteps: Int = 1,
    val stepDelayMs: Long = 1200L,
    val betweenNumbersDelayMs: Long = 2200L,
    val jitterMs: Long = 400L,
    val vibrateOnCaptcha: Boolean = true
)

object NumberQueueManager {

    private const val PREFS_NAME = "safi_autodialer_prefs"
    private const val KEY_RAW_NUMBERS = "raw_numbers"
    private const val KEY_LAST_INDEX = "last_index"

    fun parseNumbers(rawText: String, config: DialConfig): List<String> {
        val stripCode = config.countryCodeToStrip.replace("+", "").trim()
        val addCode = config.countryCodeToAdd.replace("+", "").trim()

        return rawText
            .lineSequence()
            .flatMap { line -> line.split(",", ";", "\n", "\r", "\t").asSequence() }
            .map { token -> token.replace(Regex("[^0-9+]"), "").trim() }
            .filter { token -> token.replace("+", "").length >= 5 }
            .map { rawNum ->
                var num = rawNum.removePrefix("+")
                if (config.stripCountryCode && stripCode.isNotEmpty()) {
                    if (num.startsWith(stripCode) && num.length > stripCode.length + 4) {
                        num = num.removePrefix(stripCode)
                    }
                }
                if (config.prependCountryCode && addCode.isNotEmpty()) {
                    if (!num.startsWith(addCode)) {
                        num = addCode + num
                    }
                }
                num
            }
            .filter { it.isNotEmpty() }
            .distinct()
            .toList()
    }

    fun saveSession(context: Context, rawText: String, index: Int) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_RAW_NUMBERS, rawText)
            .putInt(KEY_LAST_INDEX, index.coerceAtLeast(0))
            .apply()
    }

    fun loadRawNumbers(context: Context): String {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_RAW_NUMBERS, "")
            .orEmpty()
    }

    fun loadLastIndex(context: Context): Int {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_LAST_INDEX, 0)
    }
}
