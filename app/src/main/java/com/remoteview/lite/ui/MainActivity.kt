package com.remoteview.lite.ui

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.remoteview.lite.BuildConfig
import com.remoteview.lite.Prefs
import com.remoteview.lite.formatAddress
import com.remoteview.lite.net.Rtc
import com.remoteview.lite.net.Signaling
import com.remoteview.lite.service.StandbyService

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Prefs.standby(this)) runCatching { StandbyService.start(this) }
        setContent { AppTheme { MainScreen() } }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainScreen() {
    val ctx = LocalContext.current
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var address by remember { mutableStateOf(Prefs.address(ctx)) }
    var addressError by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }

    LaunchedEffect(attempt) {
        addressError = null
        try {
            address = Signaling.ensureAddress(ctx)
        } catch (e: Exception) {
            addressError = e.message ?: "Could not reach the server."
        }
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text("Remote View") }) },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(tab == 0, { tab = 0 }, { Icon(Icons.Filled.Home, null) }, label = { Text("Connect") })
                NavigationBarItem(tab == 1, { tab = 1 }, { Icon(Icons.Filled.Lock, null) }, label = { Text("Trusted") })
                NavigationBarItem(tab == 2, { tab = 2 }, { Icon(Icons.Filled.Settings, null) }, label = { Text("Settings") })
            }
        }
    ) { pad ->
        Box(Modifier.padding(pad)) {
            when (tab) {
                0 -> ConnectTab(address, addressError) { attempt++ }
                1 -> TrustedTab()
                else -> SettingsTab()
            }
        }
    }
}

@Composable
private fun TabColumn(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) { content() }
}

@Composable
private fun ConnectTab(address: String?, error: String?, onRetry: () -> Unit) {
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var target by rememberSaveable { mutableStateOf("") }

    TabColumn {
        Card {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                Text("Your device address", style = MaterialTheme.typography.labelLarge)
                when {
                    address != null -> Text(
                        formatAddress(address),
                        style = MaterialTheme.typography.displaySmall,
                        fontWeight = FontWeight.Bold
                    )
                    error != null -> {
                        Text(error, color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = onRetry) { Text("Try again") }
                    }
                    else -> Text("Getting address…", style = MaterialTheme.typography.titleLarge)
                }
                Text(
                    "Share this with the person who will view this device.",
                    style = MaterialTheme.typography.bodySmall
                )
                if (address != null) {
                    Row {
                        TextButton(onClick = { clipboard.setText(AnnotatedString(address)) }) { Text("Copy") }
                        TextButton(onClick = {
                            val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                                .putExtra(Intent.EXTRA_TEXT, "My Remote View address: ${formatAddress(address)}")
                            ctx.startActivity(Intent.createChooser(send, "Share address"))
                        }) { Text("Share") }
                    }
                }
            }
        }

        Card {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("View another device", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(
                    value = target,
                    onValueChange = { v -> target = v.filter(Char::isDigit).take(9) },
                    label = { Text("Device address (9 digits)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
                if (target.isNotEmpty() && target == address) {
                    Text("That is this device's own address.", color = MaterialTheme.colorScheme.error)
                }
                Button(
                    onClick = { ctx.startActivity(ViewerActivity.intent(ctx, target)) },
                    enabled = target.length == 9 && target != address,
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Connect") }
                Text(
                    "View only: you can see the screen and hear the microphone, but cannot control the device.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

        PermissionsCard()
    }
}

private fun granted(ctx: Context, p: String) =
    ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED

@Composable
private fun PermissionsCard() {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { tick++ }
    val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }

    @Suppress("UNUSED_VARIABLE") val refresh = tick // recompute on resume / after a grant
    val notifOk = if (Build.VERSION.SDK_INT >= 33) granted(ctx, Manifest.permission.POST_NOTIFICATIONS)
    else NotificationManagerCompat.from(ctx).areNotificationsEnabled()
    val micOk = granted(ctx, Manifest.permission.RECORD_AUDIO)
    val batteryOk = ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)
    val fullScreenOk = if (Build.VERSION.SDK_INT >= 34)
        ctx.getSystemService(NotificationManager::class.java).canUseFullScreenIntent() else true

    Card {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Permissions for being viewed", style = MaterialTheme.typography.titleMedium)
            Text(
                "Needed on the device that others will view. Screen capture is asked for at the start of each session.",
                style = MaterialTheme.typography.bodySmall
            )
            PermRow("Notifications", "Shows requests and the red-dot session indicator.", notifOk) {
                if (Build.VERSION.SDK_INT >= 33) askPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                else ctx.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName))
            }
            PermRow("Microphone", "Lets the viewer hear this device's microphone.", micOk) {
                askPermission.launch(Manifest.permission.RECORD_AUDIO)
            }
            if (Build.VERSION.SDK_INT >= 34) {
                PermRow("Full-screen requests", "Shows incoming requests over the lock screen.", fullScreenOk) {
                    ctx.startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                        Uri.parse("package:${ctx.packageName}")))
                }
            }
            PermRow("Run in background", "Stops the system from cutting off incoming requests.", batteryOk) {
                @Suppress("BatteryLife")
                ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:${ctx.packageName}")))
            }
        }
    }
}

@Composable
private fun PermRow(title: String, desc: String, ok: Boolean, onGrant: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(desc, style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.width(8.dp))
        if (ok) Text("Allowed", color = MaterialTheme.colorScheme.primary)
        else OutlinedButton(onClick = { runCatching { onGrant() } }) { Text("Allow") }
    }
}

@Composable
private fun TrustedTab() {
    val ctx = LocalContext.current
    var unattended by remember { mutableStateOf(Prefs.unattended(ctx)) }
    var list by remember { mutableStateOf(Prefs.trusted(ctx)) }
    var newAddr by rememberSaveable { mutableStateOf("") }
    var newName by rememberSaveable { mutableStateOf("") }

    TabColumn {
        Card {
            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Unattended access", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Trusted devices can connect without the Accept step. Android still asks for one tap on " +
                            "\"Start\" to share the screen each time.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Spacer(Modifier.width(8.dp))
                Switch(checked = unattended, onCheckedChange = { unattended = it; Prefs.setUnattended(ctx, it) })
            }
        }

        Card {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Add a trusted device", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(
                    value = newAddr,
                    onValueChange = { v -> newAddr = v.filter(Char::isDigit).take(9) },
                    label = { Text("Device address (9 digits)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it.take(40) },
                    label = { Text("Name (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = {
                        Prefs.addTrusted(ctx, newAddr, newName)
                        list = Prefs.trusted(ctx)
                        newAddr = ""; newName = ""
                    },
                    enabled = newAddr.length == 9,
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Add") }
            }
        }

        Text("Trusted devices", style = MaterialTheme.typography.titleMedium)
        if (list.isEmpty()) {
            Text("No trusted devices yet.", style = MaterialTheme.typography.bodyMedium)
        }
        list.forEach { d ->
            Card {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(d.label.ifBlank { formatAddress(d.address) }, style = MaterialTheme.typography.bodyLarge)
                        if (d.label.isNotBlank()) Text(formatAddress(d.address), style = MaterialTheme.typography.bodySmall)
                    }
                    IconButton(onClick = { Prefs.removeTrusted(ctx, d.address); list = Prefs.trusted(ctx) }) {
                        Icon(Icons.Filled.Delete, contentDescription = "Remove")
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsTab() {
    val ctx = LocalContext.current
    var standby by remember { mutableStateOf(Prefs.standby(ctx)) }

    TabColumn {
        Card {
            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Receive requests in background", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Keeps a small connection open so requests arrive when the app is closed.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Spacer(Modifier.width(8.dp))
                Switch(checked = standby, onCheckedChange = {
                    standby = it
                    Prefs.setStandby(ctx, it)
                    if (it) runCatching { StandbyService.start(ctx) } else StandbyService.stop(ctx)
                })
            }
        }

        Card {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("While this device is being viewed", style = MaterialTheme.typography.titleMedium)
                Text("• A red-dot notification stays in the notification bar, with a Stop button.")
                Text("• Android also shows its own screen-cast icon and green microphone dot.")
                Text("• Tap Stop at any time to end the session immediately.")
            }
        }

        Card {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("About", style = MaterialTheme.typography.titleMedium)
                Text("Version ${BuildConfig.VERSION_NAME}")
                HorizontalDivider()
                Text(
                    if (Rtc.turnConfigured()) "Relay server: configured (works on mobile data)"
                    else "Relay server: not configured (mobile data connections may fail)",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}
