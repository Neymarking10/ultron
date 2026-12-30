package com.example.ultronpay

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import java.util.Locale

class QuickPayVoiceActivity : ComponentActivity() {
    private var recognizer: SpeechRecognizer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            Toast.makeText(this, "Open Ultron AI once to grant Mic permission", Toast.LENGTH_SHORT).show()
            startActivity(Intent(this, MainActivity::class.java))
            finish()
            return
        }

        val recipients = loadRecipients(this)

        setContent {
            var statusText by remember {
                mutableStateOf("Listening...\n• \"Ultron pay Rahul 250\"\n• \"Ultron WhatsApp call Mom\"\n• \"Ultron message Rahul bro where are you\"")
            }

            DisposableEffect(Unit) {
                if (SpeechRecognizer.isRecognitionAvailable(this@QuickPayVoiceActivity)) {
                    val sr = SpeechRecognizer.createSpeechRecognizer(this@QuickPayVoiceActivity)
                    recognizer = sr
                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
                    }
                    sr.setRecognitionListener(object : RecognitionListener {
                        override fun onReadyForSpeech(params: Bundle?) {}
                        override fun onBeginningOfSpeech() {}
                        override fun onRmsChanged(rmsdB: Float) {}
                        override fun onBufferReceived(buffer: ByteArray?) {}
                        override fun onEndOfSpeech() {}
                        override fun onError(error: Int) {
                            statusText = "No command heard. Tap to close."
                        }
                        override fun onResults(results: Bundle?) {
                            val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                ?.firstOrNull().orEmpty()
                            val action = parseUltronAction(spoken, recipients)
                            if (action != null) {
                                statusText = action.summaryTitle()
                                executeUltronAction(this@QuickPayVoiceActivity, action)
                                finish()
                            } else {
                                statusText = "Heard: \"$spoken\"\nTarget not matched."
                            }
                        }
                        override fun onPartialResults(partialResults: Bundle?) {
                            val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                ?.firstOrNull()
                            if (!partial.isNullOrBlank()) statusText = "\"$partial...\""
                        }
                        override fun onEvent(eventType: Int, params: Bundle?) {}
                    })
                    sr.startListening(intent)
                } else {
                    statusText = "Speech recognition unavailable"
                }

                onDispose {
                    try {
                        recognizer?.stopListening()
                        recognizer?.destroy()
                    } catch (_: Exception) {}
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.72f))
                    .clickable { finish() },
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    color = Color(0xFF141722),
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier
                        .padding(24.dp)
                        .border(2.dp, Color(0xFFFF2A4B), RoundedCornerShape(20.dp))
                ) {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "ULTRON COMMAND",
                            color = Color(0xFFFF2A4B),
                            fontWeight = FontWeight.Black,
                            fontSize = 16.sp,
                            letterSpacing = 1.5.sp
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = statusText,
                            color = Color.White,
                            fontSize = 14.sp,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        try {
            recognizer?.stopListening()
            recognizer?.destroy()
        } catch (_: Exception) {}
        finish()
    }
}
