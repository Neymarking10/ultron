package com.example.ultronpay

import android.Manifest
import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.ContactsContract
import android.provider.MediaStore
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.ImageAnalysis
import androidx.camera.mlkit.vision.MlKitAnalyzer
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.barcode.BarcodeScanning
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale

data class SavedRecipient(
    val id: String,
    val customName: String,
    val alias: String,
    val upiId: String,
    val phone: String = ""
)

sealed class UltronAction {
    data class PayFamPay(val person: SavedRecipient, val amount: String) : UltronAction()
    data class WhatsAppMessage(val person: SavedRecipient, val message: String) : UltronAction()
    data class WhatsAppCall(val person: SavedRecipient, val isVideo: Boolean) : UltronAction()
    data class PhoneCall(val person: SavedRecipient) : UltronAction()
    data class PlaySong(val song: String) : UltronAction()

    fun summaryTitle(): String = when (this) {
        is PayFamPay -> "₹$amount ➔ ${person.customName} (FamPay)"
        is WhatsAppMessage -> "WhatsApp Msg ➔ ${person.customName}: \"$message\""
        is WhatsAppCall -> "WhatsApp ${if (isVideo) "Video " else ""}Call ➔ ${person.customName}"
        is PhoneCall -> "Calling ${person.customName}..."
        is PlaySong -> "Spotify ➔ $song"
    }

    fun spokenFeedback(): String = when (this) {
        is PayFamPay -> "Sending $amount rupees to ${person.customName}"
        is WhatsAppMessage -> "Sending WhatsApp message to ${person.customName}"
        is WhatsAppCall -> "Starting WhatsApp ${if (isVideo) "video " else ""}call with ${person.customName}"
        is PhoneCall -> "Calling ${person.customName}"
        is PlaySong -> "Playing $song"
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                UltronPayApp()
            }
        }
    }
}

@Composable
fun UltronPayApp() {
    val context = LocalContext.current
    val permissions = buildList {
        add(Manifest.permission.RECORD_AUDIO)
        add(Manifest.permission.CAMERA)
        add(Manifest.permission.CALL_PHONE)
        add(Manifest.permission.READ_CONTACTS)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.POST_NOTIFICATIONS)
        }
    }.toTypedArray()

    var hasAudioPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        hasAudioPermission = result[Manifest.permission.RECORD_AUDIO] == true
    }

    LaunchedEffect(Unit) {
        launcher.launch(permissions)
    }

    UltronMainScreen(hasAudioPermission = hasAudioPermission)
}

@Composable
fun UltronMainScreen(hasAudioPermission: Boolean) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val bgDark = Color(0xFF0A0B10)
    val cardDark = Color(0xFF141722)
    val ultronRed = Color(0xFFFF2A4B)
    val ultronGlow = Color(0xFFFF6B81)
    val cyanAccent = Color(0xFF00E5FF)
    val waGreen = Color(0xFF25D366)

    val recipients = remember { mutableStateListOf<SavedRecipient>().apply { addAll(loadRecipients(context)) } }

    var isListening by remember { mutableStateOf(false) }
    var wakeModeActive by remember { mutableStateOf(UltronWakeService.isRunning) }
    var spokenText by remember {
        mutableStateOf("Try saying:\n• \"Ultron pay Rahul 250\"\n• \"Ultron WhatsApp call Mom\"\n• \"Ultron message Rahul bro where are you\"")
    }
    var pendingAction by remember { mutableStateOf<UltronAction?>(null) }
    var autoLaunchTimer by remember { mutableIntStateOf(0) }
    var autoLaunchEnabled by remember { mutableStateOf(true) }

    var showAddDialog by remember { mutableStateOf(false) }
    var showQrScanner by remember { mutableStateOf(false) }
    var editContactId by remember { mutableStateOf<String?>(null) }
    var inputName by remember { mutableStateOf("") }
    var inputAlias by remember { mutableStateOf("") }
    var inputUpiId by remember { mutableStateOf("") }
    var inputPhone by remember { mutableStateOf("") }

    var tts by remember { mutableStateOf<TextToSpeech?>(null) }
    DisposableEffect(Unit) {
        val engine = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale.US
                tts?.setPitch(0.82f)
                tts?.setSpeechRate(1.05f)
            }
        }
        tts = engine
        onDispose {
            engine.stop()
            engine.shutdown()
        }
    }

    fun speak(msg: String) {
        tts?.speak(msg, TextToSpeech.QUEUE_FLUSH, null, "ultron_utt")
    }

    val speechRecognizer = remember {
        if (SpeechRecognizer.isRecognitionAvailable(context)) {
            SpeechRecognizer.createSpeechRecognizer(context)
        } else null
    }

    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                wakeModeActive = UltronWakeService.isRunning
            }
            if (event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) {
                isListening = false
                try {
                    speechRecognizer?.stopListening()
                    speechRecognizer?.cancel()
                } catch (_: Exception) {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            try { speechRecognizer?.destroy() } catch (_: Exception) {}
        }
    }

    fun toggleBackgroundWake(enable: Boolean) {
        if (enable && !hasAudioPermission) {
            Toast.makeText(context, "Allow Microphone permission first", Toast.LENGTH_SHORT).show()
            return
        }
        val serviceIntent = Intent(context, UltronWakeService::class.java).apply {
            action = if (enable) UltronWakeService.ACTION_START else UltronWakeService.ACTION_STOP
        }
        if (enable) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(serviceIntent)
            } else {
                context.startService(serviceIntent)
            }
            speak("Ultron standby activated")
        } else {
            context.startService(serviceIntent)
            speak("Standby offline")
        }
        wakeModeActive = enable
    }

    fun startVoiceCommand() {
        if (!hasAudioPermission) {
            Toast.makeText(context, "Please allow Microphone permission first", Toast.LENGTH_SHORT).show()
            return
        }
        if (speechRecognizer == null) {
            Toast.makeText(context, "Speech recognition unavailable", Toast.LENGTH_SHORT).show()
            return
        }

        if (wakeModeActive) {
            context.startService(
                Intent(context, UltronWakeService::class.java).apply {
                    action = UltronWakeService.ACTION_STOP
                }
            )
            wakeModeActive = false
        }

        pendingAction = null
        autoLaunchTimer = 0
        isListening = true
        spokenText = "Listening... Say Pay, Call, or WhatsApp message..."

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
        }

        speechRecognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {
                isListening = false
            }
            override fun onError(error: Int) {
                isListening = false
                spokenText = "Didn't catch that. Tap Core to speak."
            }
            override fun onResults(results: Bundle?) {
                isListening = false
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                val raw = matches.firstOrNull().orEmpty()
                spokenText = "\"$raw\""

                val parsed = parseUltronAction(raw, recipients)
                if (parsed != null) {
                    pendingAction = parsed
                    speak(parsed.spokenFeedback())
                    if (autoLaunchEnabled) {
                        autoLaunchTimer = 2
                    }
                } else {
                    speak("Target not matched.")
                    spokenText = "Heard: \"$raw\"\nCould not match target or details. Make sure UPI ID or Phone is saved!"
                }
            }
            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (!partial.isNullOrBlank()) {
                    spokenText = "\"$partial...\""
                }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        speechRecognizer.startListening(intent)
    }

    LaunchedEffect(pendingAction, autoLaunchTimer) {
        val current = pendingAction
        if (current != null && autoLaunchEnabled && autoLaunchTimer > 0) {
            delay(1000L)
            if (autoLaunchTimer == 1) {
                autoLaunchTimer = 0
                executeUltronAction(context, current)
                pendingAction = null
            } else {
                autoLaunchTimer -= 1
            }
        }
    }

    val pulseTransition = rememberInfiniteTransition(label = "pulse")
    val pulseScale by pulseTransition.animateFloat(
        initialValue = 0.94f,
        targetValue = 1.06f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "scale"
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(bgDark)
            .padding(top = 38.dp, start = 16.dp, end = 16.dp, bottom = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = "ULTRON AI",
                    color = ultronRed,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = 2.sp
                )
                Text(
                    text = "FAMPAY • WHATSAPP • CALLS",
                    color = Color.Gray,
                    fontSize = 10.sp,
                    letterSpacing = 1.sp
                )
            }

            Surface(
                color = if (wakeModeActive) Color(0xFF0B2E1E) else cardDark,
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier
                    .border(1.dp, if (wakeModeActive) Color(0xFF00E676) else Color.DarkGray, RoundedCornerShape(20.dp))
                    .clickable { toggleBackgroundWake(!wakeModeActive) }
            ) {
                Text(
                    text = if (wakeModeActive) "● Wake Listen: ON" else "○ Wake Listen: OFF",
                    color = if (wakeModeActive) Color(0xFF00E676) else Color.LightGray,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        Box(
            modifier = Modifier
                .size(130.dp)
                .clickable { startVoiceCommand() },
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val radius = (size.minDimension / 2f) * (if (isListening || wakeModeActive) pulseScale else 1f)
                drawCircle(
                    color = if (isListening || wakeModeActive) ultronRed.copy(alpha = 0.25f) else ultronRed.copy(alpha = 0.1f),
                    radius = radius
                )
                drawCircle(
                    color = if (isListening) ultronGlow else ultronRed,
                    radius = radius * 0.82f,
                    style = Stroke(width = if (isListening) 8f else 5f)
                )
                drawCircle(
                    color = cyanAccent.copy(alpha = 0.6f),
                    radius = radius * 0.66f,
                    style = Stroke(width = 2f)
                )
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = if (isListening) "LISTENING" else if (wakeModeActive) "STANDBY" else "SPEAK",
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    letterSpacing = 1.5.sp
                )
                Text(
                    text = if (wakeModeActive) "SAY \"ULTRON...\"" else "TAP CORE",
                    color = ultronGlow,
                    fontSize = 9.sp
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        Surface(
            color = cardDark,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = spokenText,
                color = Color.White,
                fontSize = 12.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(10.dp)
            )
        }

        pendingAction?.let { action ->
            Spacer(modifier = Modifier.height(10.dp))
            Surface(
                color = Color(0xFF240B12),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.5.dp, ultronRed, RoundedCornerShape(16.dp))
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = if (autoLaunchTimer > 0) "EXECUTING IN ${autoLaunchTimer}s..." else "READY",
                        color = ultronGlow,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = action.summaryTitle(),
                        color = Color.White,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Black,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(
                            onClick = {
                                pendingAction = null
                                autoLaunchTimer = 0
                                speak("Cancelled")
                            }
                        ) {
                            Text("Cancel", color = Color.White)
                        }
                        Button(
                            onClick = {
                                autoLaunchTimer = 0
                                executeUltronAction(context, action)
                                pendingAction = null
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = ultronRed)
                        ) {
                            Text("Execute Now", color = Color.White, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "TARGETS (${recipients.size})",
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { showQrScanner = true },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = cardDark)
                ) {
                    Text("Scan QR", color = cyanAccent, fontSize = 12.sp)
                }
                Button(
                    onClick = {
                        editContactId = null
                        inputName = ""
                        inputAlias = ""
                        inputUpiId = ""
                        inputPhone = ""
                        showAddDialog = true
                    },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = ultronRed)
                ) {
                    Text("+ Add Person", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        if (recipients.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "No people added yet.\nTap '+ Add Person' to save a Name, UPI ID (for FamPay), and Phone Number (for WhatsApp Calls & Messages).",
                    color = Color.Gray,
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(recipients, key = { it.id }) { person ->
                    Surface(
                        color = cardDark,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = person.customName,
                                        color = Color.White,
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    if (person.alias.isNotBlank()) {
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = "(${person.alias})",
                                            color = cyanAccent,
                                            fontSize = 12.sp
                                        )
                                    }
                                }
                                if (person.upiId.isNotBlank()) {
                                    Text(text = "UPI: ${person.upiId}", color = Color.Gray, fontSize = 11.sp)
                                }
                                if (person.phone.isNotBlank()) {
                                    Text(text = "WA / Call: ${person.phone}", color = waGreen, fontSize = 11.sp)
                                }
                            }

                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = "Edit",
                                    color = cyanAccent,
                                    fontSize = 12.sp,
                                    modifier = Modifier
                                        .clickable {
                                            editContactId = person.id
                                            inputName = person.customName
                                            inputAlias = person.alias
                                            inputUpiId = person.upiId
                                            inputPhone = person.phone
                                            showAddDialog = true
                                        }
                                        .padding(6.dp)
                                )
                                Text(
                                    text = "✕",
                                    color = ultronRed,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .clickable {
                                            recipients.remove(person)
                                            saveRecipients(context, recipients)
                                        }
                                        .padding(6.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        AlertDialog(
            onDismissRequest = { showAddDialog = false },
            containerColor = cardDark,
            title = {
                Text(
                    text = if (editContactId == null) "Add Person to Ultron" else "Edit Person",
                    color = Color.White,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = inputName,
                        onValueChange = { inputName = it },
                        label = { Text("Name (e.g. Rahul)") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = inputAlias,
                        onValueChange = { inputAlias = it },
                        label = { Text("Nickname (e.g. Bro, Mom)") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = inputPhone,
                        onValueChange = { inputPhone = it },
                        label = { Text("Phone w/ Country Code (e.g. 919876543210)") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = inputUpiId,
                        onValueChange = { inputUpiId = it },
                        label = { Text("FamPay / UPI ID (optional, e.g. rahul@fam)") },
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val cleanName = inputName.trim()
                        val cleanUpi = inputUpiId.trim()
                        val cleanPhone = inputPhone.trim().replace(" ", "").replace("-", "")
                        if (cleanName.isNotEmpty() && (cleanUpi.contains("@") || cleanPhone.length >= 10)) {
                            if (editContactId != null) {
                                val idx = recipients.indexOfFirst { it.id == editContactId }
                                if (idx >= 0) {
                                    recipients[idx] = SavedRecipient(
                                        id = editContactId!!,
                                        customName = cleanName,
                                        alias = inputAlias.trim(),
                                        upiId = cleanUpi,
                                        phone = cleanPhone
                                    )
                                }
                            } else {
                                recipients.add(
                                    0,
                                    SavedRecipient(
                                        id = System.currentTimeMillis().toString(),
                                        customName = cleanName,
                                        alias = inputAlias.trim(),
                                        upiId = cleanUpi,
                                        phone = cleanPhone
                                    )
                                )
                            }
                            saveRecipients(context, recipients)
                            showAddDialog = false
                        } else {
                            Toast.makeText(context, "Enter a Name + Phone Number or UPI ID", Toast.LENGTH_SHORT).show()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ultronRed)
                ) {
                    Text("Save", color = Color.White)
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { showAddDialog = false }) {
                    Text("Cancel", color = Color.White)
                }
            }
        )
    }

    if (showQrScanner) {
        QrScannerOverlay(
            onQrDetected = { upiId, payeeName ->
                showQrScanner = false
                editContactId = null
                inputUpiId = upiId
                inputName = payeeName
                inputAlias = ""
                inputPhone = ""
                showAddDialog = true
            },
            onClose = { showQrScanner = false }
        )
    }
}

@Composable
fun QrScannerOverlay(
    onQrDetected: (upiId: String, payeeName: String) -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var scanned by remember { mutableStateOf(false) }

    val controller = remember {
        LifecycleCameraController(context).apply {
            bindToLifecycle(lifecycleOwner)
        }
    }

    LaunchedEffect(Unit) {
        val scanner = BarcodeScanning.getClient()
        val executor = ContextCompat.getMainExecutor(context)
        val analyzer = MlKitAnalyzer(
            listOf(scanner),
            ImageAnalysis.COORDINATE_SYSTEM_VIEW_REFERENCED,
            executor
        ) { result ->
            if (!scanned) {
                val barcodes = result.getValue(scanner).orEmpty()
                for (barcode in barcodes) {
                    val raw = barcode.rawValue.orEmpty()
                    if (raw.startsWith("upi://pay", ignoreCase = true)) {
                        val uri = Uri.parse(raw)
                        val pa = uri.getQueryParameter("pa").orEmpty()
                        val pn = uri.getQueryParameter("pn").orEmpty()
                        if (pa.isNotBlank()) {
                            scanned = true
                            onQrDetected(pa, pn)
                            break
                        }
                    }
                }
            }
        }
        controller.setImageAnalysisAnalyzer(executor, analyzer)
    }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            factory = { ctx ->
                PreviewView(ctx).apply { this.controller = controller }
            },
            modifier = Modifier.fillMaxSize()
        )
        Text(
            text = "Point at any FamPay / UPI QR Code",
            color = Color.White,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 48.dp)
                .background(Color.Black.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
                .padding(horizontal = 16.dp, vertical = 8.dp)
        )
        Button(
            onClick = onClose,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 40.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF2A4B))
        ) {
            Text("Cancel Scan", color = Color.White)
        }
    }
}

// --- MULTI-INTENT VOICE PARSER (Pay, WhatsApp Call, WhatsApp Msg, Phone Call) ---
fun parseUltronAction(
    spoken: String,
    recipients: List<SavedRecipient>
): UltronAction? {
    val clean = spoken.lowercase(Locale.getDefault()).trim()

    // Music: "ultron play <song>" needs no saved person
    Regex("^(?:(?:hey )?ultron[,\\s]+)?play\\s+(.+?)(?:\\s+on spotify)?$").find(clean)?.let {
        return UltronAction.PlaySong(it.groupValues[1])
    }

    // Match whole words only; the name spoken first wins
    val found = recipients.flatMap { r ->
        listOf(r.customName, r.alias).filter { it.isNotBlank() }.mapNotNull { key ->
            val k = key.lowercase(Locale.getDefault())
            Regex("(?<![\\p{L}\\p{M}\\p{N}])" + Regex.escape(k) + "(?![\\p{L}\\p{M}\\p{N}])")
                .find(clean)?.let { Triple(r, k, it.range.first) }
        }
    }.minWithOrNull(compareBy<Triple<SavedRecipient, String, Int>> { it.third }.thenByDescending { it.second.length })
        ?: return null
    val person = found.first
    val matchedAlias = found.second

    // 1. Check WhatsApp Message ("ultron message rahul hello bro" / "ultron whatsapp rahul hi")
    if (clean.contains("message") || clean.contains("msg") || clean.contains("text") ||
        (clean.contains("whatsapp") && !clean.contains("call"))
    ) {
        if (person.phone.isBlank()) return null
        val afterName = clean.substringAfter(matchedAlias, "").trim()
            .removePrefix("that")
            .removePrefix("saying")
            .trim()
        val msgBody = if (afterName.isNotBlank()) afterName else "Hey!"
        return UltronAction.WhatsAppMessage(person, msgBody)
    }

    // 2. Calls: "sim mom" / "call mom" use the SIM, "whatsapp call mom" uses WhatsApp
    val wantsSim = Regex("\\bsim\\b").containsMatchIn(clean)
    if (wantsSim || clean.contains("call")) {
        if (person.phone.isBlank()) return null
        val isVideo = clean.contains("video")
        return if (!wantsSim && (clean.contains("whatsapp") || isVideo)) {
            UltronAction.WhatsAppCall(person, isVideo)
        } else {
            UltronAction.PhoneCall(person)
        }
    }

    // 3. Check Payment ("ultron pay rahul 250")
    val amountRegex = Regex("""\b(\d+(?:\.\d{1,2})?)\b""")
    val amountMatch = amountRegex.find(
        clean.replace("rupees", "").replace("rupee", "").replace("rs", "").replace("₹", "")
    )
    if (amountMatch != null && person.upiId.contains("@")) {
        return UltronAction.PayFamPay(person, amountMatch.groupValues[1])
    }

    return null
}

// --- EXECUTE FAMPAY, WHATSAPP MESSAGE, OR WHATSAPP CALL ---
fun executeUltronAction(context: Context, action: UltronAction) {
    when (action) {
        is UltronAction.PayFamPay -> {
            val uri = Uri.Builder()
                .scheme("upi")
                .authority("pay")
                .appendQueryParameter("pa", action.person.upiId)
                .appendQueryParameter("pn", action.person.customName)
                .appendQueryParameter("am", action.amount)
                .appendQueryParameter("cu", "INR")
                .appendQueryParameter("tn", "Sent via Ultron AI")
                .build()

            val famPayIntent = Intent(Intent.ACTION_VIEW, uri).apply {
                setPackage("com.fampay.in")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(famPayIntent)
            } catch (_: Exception) {
                val chooser = Intent.createChooser(Intent(Intent.ACTION_VIEW, uri), "Pay ₹${action.amount}").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                try { context.startActivity(chooser) } catch (_: Exception) {
                    Toast.makeText(context, "FamPay / UPI app not found", Toast.LENGTH_SHORT).show()
                }
            }
        }

        is UltronAction.WhatsAppMessage -> {
            val formattedPhone = formatIndianPhone(action.person.phone)
            val encodedText = URLEncoder.encode(action.message, "UTF-8")
            val waUri = Uri.parse("https://api.whatsapp.com/send?phone=$formattedPhone&text=$encodedText")
            if (UltronAutoSendService.isEnabled) {
                UltronAutoSendService.arm(action.message)
            } else {
                Toast.makeText(context, "Turn on Ultron Auto Send in Accessibility settings", Toast.LENGTH_LONG).show()
            }
            val waIntent = Intent(Intent.ACTION_VIEW, waUri).apply {
                setPackage("com.whatsapp")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(waIntent)
            } catch (_: Exception) {
                // Fallback to browser/chooser if WhatsApp Business or standard differs
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, waUri).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    })
                } catch (_: Exception) {
                    Toast.makeText(context, "WhatsApp not installed", Toast.LENGTH_SHORT).show()
                }
            }
        }

        is UltronAction.WhatsAppCall -> {
            val formattedPhone = formatIndianPhone(action.person.phone)
            val mimeType = if (action.isVideo) {
                "vnd.android.cursor.item/vnd.com.whatsapp.video.call"
            } else {
                "vnd.android.cursor.item/vnd.com.whatsapp.voip.call"
            }

            // Look up WhatsApp raw contact ID from phone book
            val contactDataId = findWhatsAppContactDataId(context, formattedPhone, mimeType)
            if (contactDataId != null) {
                val callIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(
                        Uri.parse("content://com.android.contacts/data/$contactDataId"),
                        mimeType
                    )
                    setPackage("com.whatsapp")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                try {
                    context.startActivity(callIntent)
                    return
                } catch (_: Exception) {}
            }

            // Fallback: Open their WhatsApp chat directly if contact sync ID wasn't found
            val fallbackUri = Uri.parse("https://api.whatsapp.com/send?phone=$formattedPhone")
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, fallbackUri).apply {
                    setPackage("com.whatsapp")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
                Toast.makeText(context, "Opened WhatsApp chat for ${action.person.customName}", Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {
                Toast.makeText(context, "WhatsApp not installed", Toast.LENGTH_SHORT).show()
            }
        }

        is UltronAction.PlaySong -> {
            val playIntent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
                setPackage("com.spotify.music")
                putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
                putExtra(SearchManager.QUERY, action.song)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(playIntent)
            } catch (_: Exception) {
                Toast.makeText(context, "Spotify not installed", Toast.LENGTH_SHORT).show()
            }
        }

        is UltronAction.PhoneCall -> {
            val callIntent = Intent(Intent.ACTION_CALL, Uri.parse("tel:+${formatIndianPhone(action.person.phone)}")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(callIntent)
            } catch (_: Exception) {
                Toast.makeText(context, "Allow Phone Call permission first", Toast.LENGTH_SHORT).show()
            }
        }
    }
}

private fun formatIndianPhone(raw: String): String {
    val digits = raw.filter { it.isDigit() }
    return if (digits.length == 10) "91$digits" else digits
}

private fun findWhatsAppContactDataId(context: Context, phoneWithCode: String, mimeType: String): Long? {
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) !=
        PackageManager.PERMISSION_GRANTED
    ) return null

    val last10 = phoneWithCode.takeLast(10)
    val projection = arrayOf(
        ContactsContract.Data._ID,
        ContactsContract.Data.DATA1,
        ContactsContract.Data.MIMETYPE
    )
    val selection = "${ContactsContract.Data.MIMETYPE} = ?"
    val selectionArgs = arrayOf(mimeType)

    try {
        context.contentResolver.query(
            ContactsContract.Data.CONTENT_URI,
            projection,
            selection,
            selectionArgs,
            null
        )?.use { cursor ->
            val idIdx = cursor.getColumnIndex(ContactsContract.Data._ID)
            val dataIdx = cursor.getColumnIndex(ContactsContract.Data.DATA1)
            while (cursor.moveToNext()) {
                val data1 = cursor.getString(dataIdx).orEmpty()
                if (data1.contains(last10)) {
                    return cursor.getLong(idIdx)
                }
            }
        }
    } catch (_: Exception) {}
    return null
}

fun saveRecipients(context: Context, list: List<SavedRecipient>) {
    val arr = JSONArray()
    list.forEach {
        val obj = JSONObject()
        obj.put("id", it.id)
        obj.put("customName", it.customName)
        obj.put("alias", it.alias)
        obj.put("upiId", it.upiId)
        obj.put("phone", it.phone)
        arr.put(obj)
    }
    context.getSharedPreferences("ultron_prefs", Context.MODE_PRIVATE)
        .edit()
        .putString("recipients", arr.toString())
        .apply()
}

fun loadRecipients(context: Context): List<SavedRecipient> {
    val raw = context.getSharedPreferences("ultron_prefs", Context.MODE_PRIVATE)
        .getString("recipients", null) ?: return emptyList()
    val list = mutableListOf<SavedRecipient>()
    val arr = JSONArray(raw)
    for (i in 0 until arr.length()) {
        val obj = arr.getJSONObject(i)
        list.add(
            SavedRecipient(
                id = obj.optString("id"),
                customName = obj.optString("customName"),
                alias = obj.optString("alias"),
                upiId = obj.optString("upiId"),
                phone = obj.optString("phone")
            )
        )
    }
    return list
}
