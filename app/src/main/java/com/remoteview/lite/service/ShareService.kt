package com.remoteview.lite.service

import android.Manifest
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.remoteview.lite.Notifications
import com.remoteview.lite.net.PcObserver
import com.remoteview.lite.net.Rtc
import com.remoteview.lite.net.RtcEngine
import com.remoteview.lite.net.SessionChannel
import com.remoteview.lite.net.createOfferAwait
import com.remoteview.lite.net.setLocalAwait
import com.remoteview.lite.net.setRemoteAwait
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
import org.webrtc.ScreenCapturerAndroid
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoSource
import org.webrtc.VideoTrack

/**
 * Runs on the device being viewed. Captures the screen (MediaProjection) and the
 * microphone and streams them to the viewer. Always shows the red-dot notification
 * with a Stop button for as long as it runs.
 */
class ShareService : Service() {

    companion object {
        const val ACTION_STOP = "com.remoteview.lite.STOP"
        private const val EXTRA_SID = "sid"
        private const val EXTRA_VIEWER = "viewer"
        private const val EXTRA_RESULT = "result"
        private const val FPS = 15

        @Volatile var running = false
            private set

        fun start(ctx: Context, sid: String, viewer: String, projectionResult: Intent) {
            val i = Intent(ctx, ShareService::class.java)
                .putExtra(EXTRA_SID, sid)
                .putExtra(EXTRA_VIEWER, viewer)
                .putExtra(EXTRA_RESULT, projectionResult)
            ContextCompat.startForegroundService(ctx, i)
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var viewer = ""
    private var micOn = false
    private var ending = false
    private var connectedOnce = false

    private var egl: EglBase? = null
    private var engine: RtcEngine? = null
    private var pc: PeerConnection? = null
    private var channel: SessionChannel? = null
    private var capturer: ScreenCapturerAndroid? = null
    private var textureHelper: SurfaceTextureHelper? = null
    private var videoSource: VideoSource? = null
    private var videoTrack: VideoTrack? = null
    private var audioSource: AudioSource? = null
    private var audioTrack: AudioTrack? = null
    private val pendingIce = mutableListOf<IceCandidate>()
    private var remoteSet = false
    private val disconnectTimeout = Runnable { endSession() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            if (running) endSession() else stopSelf()
            return START_NOT_STICKY
        }
        val sid = intent?.getStringExtra(EXTRA_SID)
        val result = intent?.let { IntentCompat.getParcelableExtra(it, EXTRA_RESULT, Intent::class.java) }
        if (sid == null || result == null) {
            if (!running) stopSelf()
            return START_NOT_STICKY
        }
        if (running) { // one session at a time
            SessionChannel(sid, true).setStatus("busy")
            return START_NOT_STICKY
        }
        viewer = intent.getStringExtra(EXTRA_VIEWER) ?: ""
        micOn = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

        var type = 0
        if (Build.VERSION.SDK_INT >= 29) {
            type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            if (micOn && Build.VERSION.SDK_INT >= 30) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        ServiceCompat.startForeground(this, Notifications.ID_SESSION, Notifications.session(this, viewer, micOn, false), type)
        running = true

        try {
            startSession(sid, result)
        } catch (e: Exception) {
            endSession()
        }
        return START_NOT_STICKY
    }

    private fun startSession(sid: String, result: Intent) {
        Rtc.init(this)
        val egl = EglBase.create().also { this.egl = it }
        val engine = RtcEngine(this, egl).also { this.engine = it }
        val ch = SessionChannel(sid, isHost = true).also { channel = it }

        val pc = engine.factory.createPeerConnection(Rtc.rtcConfig(), object : PcObserver() {
            override fun onIceCandidate(c: IceCandidate) = ch.sendIce(c)
            override fun onConnectionChange(s: PeerConnection.PeerConnectionState) {
                main.post { onConnection(s) }
            }
        }) ?: throw IllegalStateException("PeerConnection failed")
        this.pc = pc

        // Screen video
        val (w, h) = captureSize()
        val cap = ScreenCapturerAndroid(result, object : MediaProjection.Callback() {
            override fun onStop() {
                main.post { endSession() } // user stopped sharing from the system UI
            }
        })
        capturer = cap
        textureHelper = SurfaceTextureHelper.create("ScreenCapture", egl.eglBaseContext)
        val vs = engine.factory.createVideoSource(true).also { videoSource = it }
        cap.initialize(textureHelper, this, vs.capturerObserver)
        cap.startCapture(w, h, FPS)
        videoTrack = engine.factory.createVideoTrack("screen0", vs).also { pc.addTrack(it, listOf("rv")) }

        // Microphone audio
        if (micOn) {
            val src = engine.factory.createAudioSource(MediaConstraints()).also { audioSource = it }
            audioTrack = engine.factory.createAudioTrack("mic0", src).also { pc.addTrack(it, listOf("rv")) }
        }

        ch.onStatus { s -> if (s == null) endSession() } // viewer disconnected
        ch.onRemoteSdp { answer ->
            scope.launch {
                try {
                    pc.setRemoteAwait(answer)
                    remoteSet = true
                    pendingIce.forEach { pc.addIceCandidate(it) }
                    pendingIce.clear()
                } catch (e: Exception) {
                    endSession()
                }
            }
        }
        ch.onRemoteIce { c -> if (remoteSet) pc.addIceCandidate(c) else pendingIce += c }

        ch.setStatus("accepted")
        scope.launch {
            try {
                val offer = pc.createOfferAwait()
                pc.setLocalAwait(offer)
                ch.sendSdp(offer)
            } catch (e: Exception) {
                endSession()
            }
        }
        // Give up if the viewer never connects.
        main.postDelayed(disconnectTimeout, 60_000)
    }

    private fun onConnection(s: PeerConnection.PeerConnectionState) {
        if (ending) return
        when (s) {
            PeerConnection.PeerConnectionState.CONNECTED -> {
                main.removeCallbacks(disconnectTimeout)
                if (!connectedOnce) {
                    connectedOnce = true
                    notifySession(true)
                }
            }
            PeerConnection.PeerConnectionState.DISCONNECTED -> {
                main.removeCallbacks(disconnectTimeout)
                main.postDelayed(disconnectTimeout, 20_000) // allow network switch / reconnect
            }
            PeerConnection.PeerConnectionState.FAILED,
            PeerConnection.PeerConnectionState.CLOSED -> endSession()
            else -> {}
        }
    }

    private fun notifySession(connected: Boolean) {
        try {
            NotificationManagerCompat.from(this)
                .notify(Notifications.ID_SESSION, Notifications.session(this, viewer, micOn, connected))
        } catch (_: SecurityException) {
        }
    }

    private fun captureSize(): Pair<Int, Int> {
        val wm = getSystemService(WindowManager::class.java)
        val (rw, rh) = if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.currentWindowMetrics.bounds
            b.width() to b.height()
        } else {
            val m = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(m)
            m.widthPixels to m.heightPixels
        }
        // Keep the short side at most 720 px for smooth streaming on mobile data.
        val scale = minOf(1.0, 720.0 / minOf(rw, rh))
        val w = ((rw * scale).toInt() / 2) * 2
        val h = ((rh * scale).toInt() / 2) * 2
        return w to h
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Rotation: re-size the capture so the picture is not squashed.
        val cap = capturer ?: return
        val (w, h) = captureSize()
        runCatching { cap.changeCaptureFormat(w, h, FPS) }
    }

    private fun endSession() {
        if (ending) return
        ending = true
        main.removeCallbacks(disconnectTimeout)
        channel?.let { it.close(); it.end() }
        runCatching { capturer?.stopCapture() }
        runCatching { capturer?.dispose() }
        runCatching { pc?.dispose() }
        runCatching { videoTrack?.dispose() }
        runCatching { audioTrack?.dispose() }
        runCatching { videoSource?.dispose() }
        runCatching { audioSource?.dispose() }
        runCatching { textureHelper?.dispose() }
        engine?.dispose()
        runCatching { egl?.release() }
        running = false
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        endSession()
        scope.cancel()
        super.onDestroy()
    }
}
