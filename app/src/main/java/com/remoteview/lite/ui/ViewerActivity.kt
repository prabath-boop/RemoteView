package com.remoteview.lite.ui

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import com.remoteview.lite.formatAddress
import com.remoteview.lite.net.PcObserver
import com.remoteview.lite.net.Rtc
import com.remoteview.lite.net.RtcEngine
import com.remoteview.lite.net.SessionChannel
import com.remoteview.lite.net.Signaling
import com.remoteview.lite.net.createAnswerAwait
import com.remoteview.lite.net.setLocalAwait
import com.remoteview.lite.net.setRemoteAwait
import kotlinx.coroutines.launch
import org.webrtc.AudioTrack
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.PeerConnection
import org.webrtc.RendererCommon
import org.webrtc.RtpTransceiver
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack

/** Viewer side: shows the remote screen and plays its microphone audio. */
class ViewerActivity : ComponentActivity() {

    companion object {
        private const val EXTRA_HOST = "host"
        fun intent(ctx: Context, host: String) =
            Intent(ctx, ViewerActivity::class.java).putExtra(EXTRA_HOST, host)
    }

    private lateinit var host: String
    private val status = mutableStateOf("Sending request…")
    private val connected = mutableStateOf(false)
    private val ended = mutableStateOf(false)
    private val audioOn = mutableStateOf(true)

    private val main = Handler(Looper.getMainLooper())
    private var accepted = false
    private var released = false

    private var egl: EglBase? = null
    private var engine: RtcEngine? = null
    private var pc: PeerConnection? = null
    private var channel: SessionChannel? = null
    private var renderer: SurfaceViewRenderer? = null
    private var remoteVideo: VideoTrack? = null
    private var remoteAudio: AudioTrack? = null
    private val pendingIce = mutableListOf<IceCandidate>()
    private var remoteSet = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        host = intent.getStringExtra(EXTRA_HOST) ?: return finish()
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        volumeControlStream = AudioManager.STREAM_MUSIC
        egl = EglBase.create()
        setContent { AppTheme { ViewerScreen() } }
        lifecycleScope.launch { start() }
    }

    private suspend fun start() {
        val sid = try {
            Signaling.startRequest(this, host)
        } catch (e: Exception) {
            finishSession(e.message ?: "Could not send the request.", removeSession = false)
            return
        }
        if (ended.value) { // cancelled while the request was being sent
            Signaling.db.getReference("sessions/$sid").removeValue()
            return
        }
        status.value = "Waiting for ${formatAddress(host)} to accept…"

        Rtc.init(this)
        val engine = RtcEngine(this, egl!!).also { this.engine = it }
        val ch = SessionChannel(sid, isHost = false).also { channel = it }

        val pc = engine.factory.createPeerConnection(Rtc.rtcConfig(), object : PcObserver() {
            override fun onIceCandidate(c: IceCandidate) = ch.sendIce(c)
            override fun onTrack(t: RtpTransceiver) {
                val track = t.receiver.track()
                main.post {
                    when (track) {
                        is VideoTrack -> { remoteVideo = track; renderer?.let { track.addSink(it) } }
                        is AudioTrack -> { remoteAudio = track; track.setEnabled(audioOn.value) }
                    }
                }
            }
            override fun onConnectionChange(s: PeerConnection.PeerConnectionState) {
                main.post { onConnection(s) }
            }
        })
        if (pc == null) {
            finishSession("Could not start the video connection.")
            return
        }
        this.pc = pc

        ch.onStatus { s ->
            when (s) {
                "pending" -> {}
                "accepted" -> { accepted = true; if (!connected.value) status.value = "Accepted. Connecting…" }
                "rejected" -> finishSession("The request was rejected.")
                "busy" -> finishSession("That device is already in another session.")
                null -> finishSession(if (connected.value) "The other device ended the session." else "The session ended.", removeSession = false)
            }
        }
        ch.onRemoteSdp { offer ->
            lifecycleScope.launch {
                try {
                    pc.setRemoteAwait(offer)
                    remoteSet = true
                    pendingIce.forEach { pc.addIceCandidate(it) }
                    pendingIce.clear()
                    val answer = pc.createAnswerAwait()
                    pc.setLocalAwait(answer)
                    ch.sendSdp(answer)
                } catch (e: Exception) {
                    finishSession("Could not connect: ${e.message}")
                }
            }
        }
        ch.onRemoteIce { c -> if (remoteSet) pc.addIceCandidate(c) else pendingIce += c }

        main.postDelayed({
            if (!connected.value && !ended.value) {
                finishSession(
                    if (accepted) "Could not connect to the device. If either phone is on mobile data, a relay (TURN) server is needed."
                    else "No response from ${formatAddress(host)}. Make sure the app is installed and online there."
                )
            }
        }, 90_000)
    }

    private fun onConnection(s: PeerConnection.PeerConnectionState) {
        if (ended.value) return
        when (s) {
            PeerConnection.PeerConnectionState.CONNECTED -> { connected.value = true; status.value = "Connected" }
            PeerConnection.PeerConnectionState.DISCONNECTED -> status.value = "Connection interrupted. Reconnecting…"
            PeerConnection.PeerConnectionState.FAILED -> finishSession("The connection was lost.")
            else -> {}
        }
    }

    private fun finishSession(message: String, removeSession: Boolean = true) {
        if (ended.value) return
        ended.value = true
        connected.value = false
        status.value = message
        if (removeSession) channel?.end()
        releaseRtc()
    }

    private fun releaseRtc() {
        if (released) return
        released = true
        main.removeCallbacksAndMessages(null)
        channel?.close()
        renderer?.let { r -> runCatching { remoteVideo?.removeSink(r) } }
        runCatching { pc?.dispose() }
        pc = null
        remoteVideo = null
        remoteAudio = null
        engine?.dispose()
        engine = null
    }

    override fun onDestroy() {
        finishSession("Closed.")
        runCatching { renderer?.release() }
        runCatching { egl?.release() }
        super.onDestroy()
    }

    @Composable
    private fun ViewerScreen() {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            AndroidView(
                factory = { c ->
                    SurfaceViewRenderer(c).also { r ->
                        r.init(egl!!.eglBaseContext, null)
                        r.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
                        r.setEnableHardwareScaler(true)
                        renderer = r
                        remoteVideo?.addSink(r)
                    }
                },
                modifier = Modifier.fillMaxSize()
            )

            if (connected.value) {
                Text(
                    "Viewing ${formatAddress(host)} · view only",
                    color = Color.White,
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.align(Alignment.TopStart).safeDrawingPadding().padding(12.dp)
                        .background(Color(0x88000000)).padding(horizontal = 8.dp, vertical = 4.dp)
                )
            } else {
                Column(
                    Modifier.align(Alignment.Center).padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    if (!ended.value) CircularProgressIndicator(color = Color.White)
                    Text(status.value, color = Color.White, textAlign = TextAlign.Center)
                }
            }

            Row(
                Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (!ended.value) {
                    if (connected.value) {
                        FilledTonalButton(onClick = {
                            audioOn.value = !audioOn.value
                            remoteAudio?.setEnabled(audioOn.value)
                        }) { Text(if (audioOn.value) "Mute audio" else "Unmute audio") }
                    }
                    Button(
                        onClick = { finishSession("You ended the session."); finish() },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                    ) { Text(if (connected.value) "Disconnect" else "Cancel") }
                } else {
                    Button(onClick = { finish() }) { Text("Close") }
                }
            }
        }
    }
}
