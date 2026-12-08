package com.remoteview.lite.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.remoteview.lite.Notifications
import com.remoteview.lite.Prefs
import com.remoteview.lite.formatAddress
import com.remoteview.lite.net.SessionChannel
import com.remoteview.lite.service.ShareService

/** Shown on the device being viewed when someone asks to connect. */
class IncomingActivity : ComponentActivity() {

    companion object {
        private const val EXTRA_SID = "sid"
        private const val EXTRA_FROM = "from"
        private const val EXTRA_NAME = "name"
        private const val EXTRA_AUTO = "auto"

        fun intent(ctx: Context, sid: String, from: String, name: String, auto: Boolean) =
            Intent(ctx, IncomingActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(EXTRA_SID, sid)
                .putExtra(EXTRA_FROM, from)
                .putExtra(EXTRA_NAME, name)
                .putExtra(EXTRA_AUTO, auto)
    }

    private lateinit var sid: String
    private lateinit var from: String
    private var name = ""
    private var channel: SessionChannel? = null
    private var handled = false

    private val projection = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val data = r.data
        if (r.resultCode == RESULT_OK && data != null) {
            handled = true
            ShareService.start(this, sid, from, data)
            finish()
        } else {
            reject() // user tapped Cancel on Android's screen-capture dialog
        }
    }

    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        requestProjection()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sid = intent.getStringExtra(EXTRA_SID) ?: return finish()
        from = intent.getStringExtra(EXTRA_FROM) ?: return finish()
        name = intent.getStringExtra(EXTRA_NAME) ?: ""
        val auto = intent.getBooleanExtra(EXTRA_AUTO, false)
        NotificationManagerCompat.from(this).cancel(Notifications.incomingId(sid))

        if (ShareService.running) {
            SessionChannel(sid, true).setStatus("busy")
            finish()
            return
        }

        channel = SessionChannel(sid, isHost = true).also { ch ->
            ch.onStatus { s ->
                if (s == null && !handled) { // viewer cancelled or timed out
                    handled = true
                    Toast.makeText(this, "The request was cancelled.", Toast.LENGTH_SHORT).show()
                    finish()
                }
            }
        }

        setContent { AppTheme { IncomingScreen(auto) } }
        if (auto && savedInstanceState == null) accept(addToTrusted = false)
    }

    private fun accept(addToTrusted: Boolean) {
        if (addToTrusted) Prefs.addTrusted(this, from, name)
        val micOk = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (micOk) requestProjection() else micPermission.launch(Manifest.permission.RECORD_AUDIO)
    }

    private fun requestProjection() {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val i = if (Build.VERSION.SDK_INT >= 34) {
            // Share the whole screen (not a single app).
            mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            mpm.createScreenCaptureIntent()
        }
        projection.launch(i)
    }

    private fun reject() {
        if (!handled) {
            handled = true
            channel?.setStatus("rejected")
        }
        finish()
    }

    override fun onDestroy() {
        channel?.close()
        super.onDestroy()
    }

    @Composable
    private fun IncomingScreen(auto: Boolean) {
        var trust by remember { mutableStateOf(false) }
        val who = formatAddress(from)
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Card {
                    Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            if (auto) "Trusted device connecting" else "Connection request",
                            style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold
                        )
                        Text(who, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                        if (name.isNotBlank()) Text(name, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            if (auto) "This device is in your trusted list. Tap \"Start\" on the next screen to share."
                            else "wants to view this screen and listen to the microphone. They cannot control the device.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        if (!auto) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked = trust, onCheckedChange = { trust = it })
                                Text("Add to trusted devices", style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            OutlinedButton(
                                onClick = { reject() },
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                                modifier = Modifier.weight(1f)
                            ) { Text("Reject") }
                            Button(onClick = { accept(trust) }, modifier = Modifier.weight(1f)) {
                                Text(if (auto) "Start" else "Accept")
                            }
                        }
                    }
                }
            }
        }
    }
}
