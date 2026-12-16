package com.safi.autodialer

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.safi.autodialer.queue.DialConfig
import com.safi.autodialer.queue.NumberQueueManager
import com.safi.autodialer.service.AutoDialAccessibilityService
import com.safi.autodialer.service.FloatingOverlayService
import com.safi.autodialer.service.RunnerStatus

class MainActivity : AppCompatActivity() {

    private lateinit var etNumbers: EditText
    private lateinit var tvStatusBox: TextView
    private var statusListener: ((RunnerStatus) -> Unit)? = null

    private val txtPicker = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            val content = contentResolver.openInputStream(uri)
                ?.bufferedReader()
                ?.use { it.readText() }
                .orEmpty()
            etNumbers.setText(content)
            NumberQueueManager.saveSession(this, content, 0)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val btnAccessibility = findViewById<Button>(R.id.btnAccessibility)
        val btnFloating = findViewById<Button>(R.id.btnFloating)
        val cbStripCode = findViewById<CheckBox>(R.id.cbStripCode)
        val etStripCode = findViewById<EditText>(R.id.etStripCode)
        val cbPrependCode = findViewById<CheckBox>(R.id.cbPrependCode)
        val etAddCode = findViewById<EditText>(R.id.etAddCode)
        val etButtonLabel = findViewById<EditText>(R.id.etButtonLabel)
        val etPhoneHint = findViewById<EditText>(R.id.etPhoneHint)
        val etOtpKeywords = findViewById<EditText>(R.id.etOtpKeywords)
        val etOtpWaitMs = findViewById<EditText>(R.id.etOtpWaitMs)
        val cbAutoBack = findViewById<CheckBox>(R.id.cbAutoBack)
        val etBackSteps = findViewById<EditText>(R.id.etBackSteps)
        val etDelayMs = findViewById<EditText>(R.id.etDelayMs)
        val btnPickTxt = findViewById<Button>(R.id.btnPickTxt)
        etNumbers = findViewById(R.id.etNumbers)
        val btnStart = findViewById<Button>(R.id.btnStart)
        val btnResumeSaved = findViewById<Button>(R.id.btnResumeSaved)
        tvStatusBox = findViewById(R.id.tvStatusBox)

        etNumbers.setText(NumberQueueManager.loadRawNumbers(this))

        btnAccessibility.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        btnFloating.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
            } else {
                startService(Intent(this, FloatingOverlayService::class.java))
            }
        }

        btnPickTxt.setOnClickListener {
            txtPicker.launch("text/*")
        }

        fun buildCurrentConfig(): DialConfig {
            val delayVal = etDelayMs.text.toString().trim().toLongOrNull()?.coerceAtLeast(500L) ?: 2200L
            val otpWaitVal = etOtpWaitMs.text.toString().trim().toLongOrNull()?.coerceIn(1500L, 60000L) ?: 12000L
            val backStepsVal = etBackSteps.text.toString().trim().toIntOrNull()?.coerceIn(1, 5) ?: 1
            return DialConfig(
                stripCountryCode = cbStripCode.isChecked,
                countryCodeToStrip = etStripCode.text.toString(),
                prependCountryCode = cbPrependCode.isChecked,
                countryCodeToAdd = etAddCode.text.toString(),
                actionButtonLabel = etButtonLabel.text.toString(),
                phoneFieldHint = etPhoneHint.text.toString(),
                otpKeywords = etOtpKeywords.text.toString(),
                maxOtpWaitMs = otpWaitVal,
                autoBackAfterSubmit = cbAutoBack.isChecked,
                autoBackSteps = backStepsVal,
                betweenNumbersDelayMs = delayVal
            )
        }

        btnStart.setOnClickListener {
            val svc = AutoDialAccessibilityService.instance
            if (svc == null) {
                Toast.makeText(this, "Pehle Accessibility Settings mein ON karein", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Pehle Floating Overlay permission dein", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            val raw = etNumbers.text.toString()
            val cfg = buildCurrentConfig()
            val parsed = NumberQueueManager.parseNumbers(raw, cfg)
            NumberQueueManager.saveSession(this, raw, 0)
            startService(Intent(this, FloatingOverlayService::class.java))
            svc.startQueue(parsed, cfg, startAtIndex = 0)
        }

        btnResumeSaved.setOnClickListener {
            val svc = AutoDialAccessibilityService.instance
            if (svc == null) {
                Toast.makeText(this, "Pehle Accessibility ON karein", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val raw = etNumbers.text.toString()
            val cfg = buildCurrentConfig()
            val parsed = NumberQueueManager.parseNumbers(raw, cfg)
            val savedIdx = NumberQueueManager.loadLastIndex(this)
            startService(Intent(this, FloatingOverlayService::class.java))
            svc.startQueue(parsed, cfg, startAtIndex = savedIdx)
        }

        val listener: (RunnerStatus) -> Unit = { st ->
            val logLines = st.recentLogs.take(6).joinToString("\n") { "${it.status} - ${it.number}" }
            tvStatusBox.text =
                "Status: ${st.state.name} • ${st.currentIndex}/${st.totalCount}\n${st.message}" +
                    if (logLines.isNotEmpty()) "\n$logLines" else ""
        }
        statusListener = listener
        AutoDialAccessibilityService.addStatusListener(listener)
    }

    override fun onDestroy() {
        statusListener?.let { AutoDialAccessibilityService.removeStatusListener(it) }
        super.onDestroy()
    }
}
