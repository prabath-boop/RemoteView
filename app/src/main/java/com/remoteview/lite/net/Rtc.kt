package com.remoteview.lite.net

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaRecorder
import com.remoteview.lite.BuildConfig
import kotlinx.coroutines.suspendCancellableCoroutine
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.audio.JavaAudioDeviceModule
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

object Rtc {
    @Volatile private var initialized = false

    fun init(ctx: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions.builder(ctx.applicationContext)
                    .createInitializationOptions()
            )
            initialized = true
        }
    }

    fun turnConfigured(): Boolean = BuildConfig.TURN_URLS.isNotBlank()

    private fun iceServers(): List<PeerConnection.IceServer> {
        val list = mutableListOf(
            PeerConnection.IceServer.builder(
                listOf("stun:stun.l.google.com:19302", "stun:stun1.l.google.com:19302")
            ).createIceServer()
        )
        val turn = BuildConfig.TURN_URLS.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        if (turn.isNotEmpty()) {
            list += PeerConnection.IceServer.builder(turn)
                .setUsername(BuildConfig.TURN_USERNAME)
                .setPassword(BuildConfig.TURN_PASSWORD)
                .createIceServer()
        }
        return list
    }

    fun rtcConfig() = PeerConnection.RTCConfiguration(iceServers()).apply {
        sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
    }
}

/** One PeerConnectionFactory + audio module, released together. */
class RtcEngine(ctx: Context, egl: EglBase) {
    private val adm = JavaAudioDeviceModule.builder(ctx.applicationContext)
        // Raw microphone (room audio), not the call-processed voice source.
        .setAudioSource(MediaRecorder.AudioSource.MIC)
        // Play received audio like media (loudspeaker, media volume).
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        .setUseHardwareAcousticEchoCanceler(false)
        .setUseHardwareNoiseSuppressor(false)
        .createAudioDeviceModule()

    val factory: PeerConnectionFactory = PeerConnectionFactory.builder()
        .setAudioDeviceModule(adm)
        .setVideoEncoderFactory(DefaultVideoEncoderFactory(egl.eglBaseContext, true, true))
        .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext))
        .createPeerConnectionFactory()

    fun dispose() {
        runCatching { factory.dispose() }
        runCatching { adm.release() }
    }
}

/** PeerConnection.Observer with empty defaults. */
open class PcObserver : PeerConnection.Observer {
    override fun onSignalingChange(s: PeerConnection.SignalingState) {}
    override fun onIceConnectionChange(s: PeerConnection.IceConnectionState) {}
    override fun onIceConnectionReceivingChange(b: Boolean) {}
    override fun onIceGatheringChange(s: PeerConnection.IceGatheringState) {}
    override fun onIceCandidate(c: IceCandidate) {}
    override fun onIceCandidatesRemoved(c: Array<out IceCandidate>) {}
    override fun onAddStream(s: MediaStream) {}
    override fun onRemoveStream(s: MediaStream) {}
    override fun onDataChannel(d: DataChannel) {}
    override fun onRenegotiationNeeded() {}
}

private abstract class CreateObserver : SdpObserver {
    override fun onSetSuccess() {}
    override fun onSetFailure(e: String?) {}
}

private abstract class SetObserver : SdpObserver {
    override fun onCreateSuccess(s: SessionDescription?) {}
    override fun onCreateFailure(e: String?) {}
}

suspend fun PeerConnection.createOfferAwait(): SessionDescription = suspendCancellableCoroutine { cont ->
    createOffer(object : CreateObserver() {
        override fun onCreateSuccess(s: SessionDescription?) { if (s != null) cont.resume(s) else cont.resumeWithException(RuntimeException("empty offer")) }
        override fun onCreateFailure(e: String?) = cont.resumeWithException(RuntimeException(e))
    }, MediaConstraints())
}

suspend fun PeerConnection.createAnswerAwait(): SessionDescription = suspendCancellableCoroutine { cont ->
    createAnswer(object : CreateObserver() {
        override fun onCreateSuccess(s: SessionDescription?) { if (s != null) cont.resume(s) else cont.resumeWithException(RuntimeException("empty answer")) }
        override fun onCreateFailure(e: String?) = cont.resumeWithException(RuntimeException(e))
    }, MediaConstraints())
}

suspend fun PeerConnection.setLocalAwait(sdp: SessionDescription): Unit = suspendCancellableCoroutine { cont ->
    setLocalDescription(object : SetObserver() {
        override fun onSetSuccess() = cont.resume(Unit)
        override fun onSetFailure(e: String?) = cont.resumeWithException(RuntimeException(e))
    }, sdp)
}

suspend fun PeerConnection.setRemoteAwait(sdp: SessionDescription): Unit = suspendCancellableCoroutine { cont ->
    setRemoteDescription(object : SetObserver() {
        override fun onSetSuccess() = cont.resume(Unit)
        override fun onSetFailure(e: String?) = cont.resumeWithException(RuntimeException(e))
    }, sdp)
}
