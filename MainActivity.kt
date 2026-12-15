package com.safi.autodialer

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.safi.autodialer.queue.DialConfig
import com.safi.autodialer.queue.NumberQueueManager
import com.safi.autodialer.service.AutoDialAccessibilityService
import com.safi.autodialer.service.FloatingOverlayService

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val context = LocalContext.current
            val status by AutoDialAccessibilityService.status.collectAsState()

            var rawNumbersText by remember {
                mutableStateOf(NumberQueueManager.loadRawNumbers(context))
            }
            var stripCountryCode by remember { mutableStateOf(false) }
            var codeToStrip by remember { mutableStateOf("") }
            var prependCountryCode by remember { mutableStateOf(false) }
            var codeToAdd by remember { mutableStateOf("") }
            var buttonLabel by remember { mutableStateOf("Send") }
            var phoneHint by remember { mutableStateOf("") }
            var delayMsText by remember { mutableStateOf("2200") }

            val txtPicker = rememberLauncherForActivityResult(
                ActivityResultContracts.GetContent()
            ) { uri: Uri? ->
                if (uri != null) {
                    val content = context.contentResolver.openInputStream(uri)
                        ?.bufferedReader()
                        ?.use { it.readText() }
                        .orEmpty()
                    rawNumbersText = content
                    NumberQueueManager.saveSession(context, content, 0)
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "SAFI Auto Dialer",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Accessibility")
                    }
                    OutlinedButton(
                        onClick = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
                                !Settings.canDrawOverlays(context)
                            ) {
                                startActivity(
                                    Intent(
                                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                        Uri.parse("package:${context.packageName}")
                                    )
                                )
                            } else {
                                context.startService(Intent(context, FloatingOverlayService::class.java))
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Floating Box")
                    }
                }

                // Country Code Controls (Numbers usually have no country code; user chooses)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Strip Existing Country Code")
                    Switch(checked = stripCountryCode, onCheckedChange = { stripCountryCode = it })
                }
                if (stripCountryCode) {
                    OutlinedTextField(
                        value = codeToStrip,
                        onValueChange = { codeToStrip = it },
                        label = { Text("Code to Strip (e.g. 977, 92)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Add Country Code Before Number")
                    Switch(checked = prependCountryCode, onCheckedChange = { prependCountryCode = it })
                }
                if (prependCountryCode) {
                    OutlinedTextField(
                        value = codeToAdd,
                        onValueChange = { codeToAdd = it },
                        label = { Text("Code to Prepend (e.g. 977, 92)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                OutlinedTextField(
                    value = buttonLabel,
                    onValueChange = { buttonLabel = it },
                    label = { Text("Target Button Text / ID (e.g. Send, Next, Continue)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = phoneHint,
                    onValueChange = { phoneHint = it },
                    label = { Text("Optional Phone Box Hint / ID (leave blank for auto)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = delayMsText,
                    onValueChange = { delayMsText = it },
                    label = { Text("Delay Between Numbers (ms)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedButton(
                    onClick = { txtPicker.launch("text/*") },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Load Numbers from .txt File")
                }

                OutlinedTextField(
                    value = rawNumbersText,
                    onValueChange = {
                        rawNumbersText = it
                        NumberQueueManager.saveSession(context, it, 0)
                    },
                    label = { Text("Numbers List (1 per line — no country code needed)") },
                    minLines = 5,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            val svc = AutoDialAccessibilityService.instance
                            if (svc == null) {
                                Toast.makeText(
                                    context,
                                    "Pehle Accessibility Settings mein SAFI Auto Dialer ON karein",
                                    Toast.LENGTH_LONG
                                ).show()
                                return@Button
                            }
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
                                !Settings.canDrawOverlays(context)
                            ) {
                                Toast.makeText(
                                    context,
                                    "Pehle Display Over Other Apps permission dein",
                                    Toast.LENGTH_LONG
                                ).show()
                                return@Button
                            }
                            val betweenDelay = delayMsText.trim().toLongOrNull()?.coerceAtLeast(500L) ?: 2200L
                            val cfg = DialConfig(
                                stripCountryCode = stripCountryCode,
                                countryCodeToStrip = codeToStrip,
                                prependCountryCode = prependCountryCode,
                                countryCodeToAdd = codeToAdd,
                                actionButtonLabel = buttonLabel,
                                phoneFieldHint = phoneHint,
                                betweenNumbersDelayMs = betweenDelay
                            )
                            val parsed = NumberQueueManager.parseNumbers(rawNumbersText, cfg)
                            NumberQueueManager.saveSession(context, rawNumbersText, 0)
                            context.startService(Intent(context, FloatingOverlayService::class.java))
                            svc.startQueue(parsed, cfg, startAtIndex = 0)
                        },
                        modifier = Modifier.weight(1.3f)
                    ) {
                        Text("Start Queue")
                    }

                    val savedIdx = NumberQueueManager.loadLastIndex(context)
                    OutlinedButton(
                        onClick = {
                            val svc = AutoDialAccessibilityService.instance
                            if (svc == null) {
                                Toast.makeText(context, "Accessibility ON karein", Toast.LENGTH_SHORT).show()
                                return@OutlinedButton
                            }
                            val betweenDelay = delayMsText.trim().toLongOrNull()?.coerceAtLeast(500L) ?: 2200L
                            val cfg = DialConfig(
                                stripCountryCode = stripCountryCode,
                                countryCodeToStrip = codeToStrip,
                                prependCountryCode = prependCountryCode,
                                countryCodeToAdd = codeToAdd,
                                actionButtonLabel = buttonLabel,
                                phoneFieldHint = phoneHint,
                                betweenNumbersDelayMs = betweenDelay
                            )
                            val parsed = NumberQueueManager.parseNumbers(rawNumbersText, cfg)
                            context.startService(Intent(context, FloatingOverlayService::class.java))
                            svc.startQueue(parsed, cfg, startAtIndex = savedIdx)
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Resume (#${savedIdx + 1})")
                    }
                }

                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "Status: ${status.state.name} • ${status.currentIndex}/${status.totalCount}",
                            fontWeight = FontWeight.Bold
                        )
                        Text(text = status.message, fontSize = 12.sp)
                        status.recentLogs.take(8).forEach { item ->
                            Text(text = "${item.status} — ${item.number}", fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }
}
