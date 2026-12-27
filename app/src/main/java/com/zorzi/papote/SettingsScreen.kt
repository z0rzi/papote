package com.zorzi.papote

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** Material You colours from the wallpaper, light or dark like the system. */
@Composable
fun PapoteTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val colors = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = colors, content = content)
}

/** What Papote needs from Android, read again on every resume. */
private class Setup(context: Context) {
    val mic = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    val service = ServiceSwitch.isOn(context)
    val canSelfHeal = ServiceSwitch.canSwitchOn(context)
    val battery = context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
    val missing = listOf(mic, service, canSelfHeal, battery).count { !it }
}

@Composable
fun SettingsScreen(prefs: Prefs, resumes: Int) {
    val context = LocalContext.current
    var changes by remember { mutableIntStateOf(0) }
    val setup = remember(resumes, changes) { Setup(context) }
    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { changes++ }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val say: (String) -> Unit = { scope.launch { snackbar.showSnackbar(it) } }
    var restarting by remember { mutableStateOf(false) }

    Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Header(setup)
            SetupCard(
                setup,
                restarting,
                onMic = { askMic.launch(Manifest.permission.RECORD_AUDIO) },
                onService = {
                    if (!ServiceSwitch.ensureOn(context) { changes++ }) context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                },
                onRestart = {
                    restarting = ServiceSwitch.forceRestart(context) {
                        restarting = false
                        changes++
                        say(if (ServiceSwitch.isOn(context)) "Bubble restarted" else "The service is still off: try again")
                    }
                    if (!restarting) context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                },
                onBattery = {
                    context.startActivity(
                        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
                    )
                },
            )
            UsageCard()
            KeyCard(prefs, resumes, say)
            ModelCard(prefs, say)
            VocabularyCard(prefs, say)
            TryCard()
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun Header(setup: Setup) {
    Row(Modifier.padding(top = 20.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(56.dp)
                .clip(CircleShape)
                // The colours of the recording waves.
                .background(Brush.linearGradient(listOf(Color(Palette.PINK), Color(Palette.PURPLE), Color(Palette.BLUE)))),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(R.drawable.ic_mic), null, tint = Color.White, modifier = Modifier.size(28.dp))
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text("Papote", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
            Text("Dictation in every app", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val ready = setup.missing == 0
        Surface(
            shape = CircleShape,
            color = if (ready) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.errorContainer,
        ) {
            Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(if (ready) Icons.Filled.CheckCircle else Icons.Filled.Warning, null, Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (ready) "Ready" else "${setup.missing} to fix", style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun Section(title: String, subtitle: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                subtitle?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            content()
        }
    }
}

@Composable
private fun SetupCard(
    setup: Setup,
    restarting: Boolean,
    onMic: () -> Unit,
    onService: () -> Unit,
    onRestart: () -> Unit,
    onBattery: () -> Unit,
) {
    Section(
        "Setup",
        when (setup.missing) {
            0 -> "Everything Papote needs is in place."
            1 -> "One thing left to set up."
            else -> "${setup.missing} things left to set up."
        },
    ) {
        SetupRow(setup.mic, "Microphone", if (setup.mic) "Allowed" else "Needed to record", "Allow", onMic)
        SetupRow(
            setup.service, "Dictation service",
            if (setup.service) "On: the bubble shows above the keyboard" else "Off: turn on Papote dictation in Accessibility",
            "Turn on", onService,
        )
        SetupRow(
            setup.canSelfHeal, "Self-healing",
            if (setup.canSelfHeal) "Turns the service back on whenever Android turns it off" else "Run this once from a computer, phone plugged in:",
        )
        if (!setup.canSelfHeal) Code("adb shell pm grant ${BuildConfig.APPLICATION_ID} android.permission.WRITE_SECURE_SETTINGS")
        SetupRow(
            setup.battery, "Battery",
            if (setup.battery) "Not optimised: Android leaves Papote running" else "Optimised: Android may stop Papote",
            "Allow", onBattery,
        )
        // Always offered: the service can look on with the bubble gone.
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            FilledTonalButton(onClick = onRestart, enabled = !restarting, modifier = Modifier.fillMaxWidth()) {
                Text(if (restarting) "Restarting…" else "Restart the bubble")
            }
            Text(
                "If the bubble no longer shows above the keyboard.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SetupRow(ok: Boolean, title: String, detail: String, action: String? = null, onAction: () -> Unit = {}) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            if (ok) Icons.Filled.CheckCircle else Icons.Filled.Warning, null,
            tint = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
        )
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (!ok && action != null) {
            Spacer(Modifier.width(8.dp))
            FilledTonalButton(onClick = onAction) { Text(action) }
        }
    }
}

@Composable
private fun Code(text: String) {
    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest) {
        SelectionContainer {
            Text(
                text, Modifier.fillMaxWidth().padding(12.dp),
                style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace,
            )
        }
    }
}

@Composable
private fun UsageCard() {
    Section("How to use") {
        UsageRow("Tap", "Records. ✓ types the text, ✕ cancels.")
        UsageRow("Hold", "Records while held; let go to type. Slide onto ✕ to cancel.")
        UsageRow(null, "Shown above the pill for the first 3 seconds: tap it, or slide up to it, to cancel and open these settings.")
        UsageRow("Drag", "Moves the bubble; it snaps to the nearer edge.")
    }
}

/** `gesture` null: the gear. */
@Composable
private fun UsageRow(gesture: String?, text: String) {
    Row {
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.width(56.dp).height(28.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                if (gesture == null) Icon(Icons.Filled.Settings, "Settings bubble", Modifier.size(18.dp))
                else Text(gesture, style = MaterialTheme.typography.labelLarge)
            }
        }
        Spacer(Modifier.width(12.dp))
        Text(text, Modifier.weight(1f).padding(top = 2.dp), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun KeyCard(prefs: Prefs, resumes: Int, say: (String) -> Unit) {
    var custom by remember { mutableStateOf(prefs.customApiKey) }
    var draft by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    val installed = remember(resumes) { prefs.installedKey }
    val active = custom.ifBlank { installed }
    val subtitle = when {
        custom.isNotBlank() -> "Your saved key · ${masked(active)}"
        active.isNotBlank() -> "From install.sh · ${masked(active)}"
        else -> "No key yet: run install.sh, or paste one below."
    }
    Section("OpenAI API key", subtitle) {
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            label = { Text(if (active.isBlank()) "API key" else "Replace with another key") },
            singleLine = true,
            visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            trailingIcon = { TextButton(onClick = { visible = !visible }) { Text(if (visible) "Hide" else "Show") } },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    prefs.customApiKey = draft
                    custom = prefs.customApiKey
                    draft = ""
                    say("Key saved")
                },
                enabled = draft.isNotBlank(),
            ) { Text("Save key") }
            if (custom.isNotBlank() && installed.isNotBlank()) {
                OutlinedButton(onClick = {
                    prefs.customApiKey = ""
                    custom = ""
                    say("Back to the key from install.sh")
                }) { Text("Use install.sh key") }
            }
        }
    }
}

/** Enough of the key to recognise it, not to use it. */
private fun masked(key: String) = if (key.length > 12) "${key.take(7)}…${key.takeLast(4)}" else "…"

@Composable
private fun ModelCard(prefs: Prefs, say: (String) -> Unit) {
    var saved by remember { mutableStateOf(prefs.model) }
    var draft by remember { mutableStateOf(saved) }
    fun save(model: String) {
        prefs.model = model
        saved = prefs.model
        draft = saved
        say("Model: $saved")
    }
    Section("Model", "The OpenAI model that transcribes. Default: ${Transcriber.DEFAULT_MODEL}.") {
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            label = { Text("Model ID") },
            singleLine = true,
            // No autocorrect or capitals in an ID.
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { save(draft) },
                enabled = draft.isNotBlank() && draft.trim() != saved,
            ) { Text("Save model") }
            if (saved != Transcriber.DEFAULT_MODEL) {
                OutlinedButton(onClick = { save(Transcriber.DEFAULT_MODEL) }) { Text("Use default") }
            }
        }
    }
}

@Composable
private fun VocabularyCard(prefs: Prefs, say: (String) -> Unit) {
    var saved by remember { mutableStateOf(prefs.vocabulary) }
    var draft by remember { mutableStateOf(saved) }
    val terms = Prompt.terms(draft).size
    val count = if (terms == 1) "1 term" else "$terms terms"
    Section("Vocabulary", "$count sent with every dictation, so names and jargon come out spelt right.") {
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
            supportingText = { Text("One term per line · # starts a comment") },
            modifier = Modifier.fillMaxWidth().height(260.dp),
        )
        Button(
            onClick = {
                prefs.vocabulary = draft
                saved = draft
                say("Vocabulary saved")
            },
            enabled = draft != saved,
        ) { Text("Save") }
    }
}

@Composable
private fun TryCard() {
    var text by remember { mutableStateOf("") }
    Section("Try it") {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            placeholder = { Text("Tap here, then the mic bubble") },
            minLines = 3,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
