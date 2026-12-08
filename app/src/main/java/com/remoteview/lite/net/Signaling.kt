package com.remoteview.lite.net

import android.content.Context
import android.os.Build
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.database.ChildEventListener
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ServerValue
import com.google.firebase.database.ValueEventListener
import com.remoteview.lite.Prefs
import kotlinx.coroutines.tasks.await
import org.webrtc.IceCandidate
import org.webrtc.SessionDescription
import kotlin.random.Random

/**
 * Firebase Realtime Database layout
 *
 *  devices/{address}            { uid, name, online, lastSeen }
 *  requests/{hostAddress}/{sid} { from, fromUid, fromName, ts }
 *  sessions/{sid}               { viewer, viewerUid, host, hostUid, status, ts,
 *                                 offer, answer, hostIce/..., viewerIce/... }
 *
 *  status: pending -> accepted | rejected | busy.  A deleted session = ended.
 */
object Signaling {
    val db: FirebaseDatabase get() = FirebaseDatabase.getInstance()
    private val auth: FirebaseAuth get() = FirebaseAuth.getInstance()

    class UserMessage(msg: String) : Exception(msg)

    fun deviceName(): String {
        val m = Build.MODEL ?: "Android"
        val b = Build.MANUFACTURER ?: ""
        return if (m.startsWith(b, ignoreCase = true)) m else "$b $m".trim()
    }

    suspend fun ensureSignedIn(): String {
        auth.currentUser?.let { return it.uid }
        return auth.signInAnonymously().await().user?.uid
            ?: throw UserMessage("Could not sign in to the connection server")
    }

    /** Returns this device's 9-digit address, creating and registering it the first time. */
    suspend fun ensureAddress(ctx: Context): String {
        val uid = try {
            ensureSignedIn()
        } catch (e: Exception) {
            throw UserMessage("No connection to the server. Check the internet connection.")
        }
        Prefs.address(ctx)?.let { addr ->
            val owner = db.getReference("devices/$addr/uid").get().await().getValue(String::class.java)
            if (owner == uid) {
                db.getReference("devices/$addr").updateChildren(
                    mapOf("name" to deviceName(), "lastSeen" to ServerValue.TIMESTAMP)
                ).await()
                return addr
            }
            if (owner == null && claim(addr, uid)) return addr
        }
        repeat(10) {
            val addr = (100_000_000 + Random.nextInt(900_000_000)).toString()
            if (claim(addr, uid)) {
                Prefs.setAddress(ctx, addr)
                return addr
            }
        }
        throw UserMessage("Could not register a device address. Try again.")
    }

    private suspend fun claim(addr: String, uid: String): Boolean = try {
        db.getReference("devices/$addr").setValue(
            mapOf("uid" to uid, "name" to deviceName(), "online" to false, "lastSeen" to ServerValue.TIMESTAMP)
        ).await()
        true
    } catch (e: Exception) {
        false // taken by another device (rules deny) or network error
    }

    fun goOnline(addr: String) {
        val ref = db.getReference("devices/$addr/online")
        ref.onDisconnect().setValue(false)
        ref.setValue(true)
    }

    fun goOffline(addr: String) {
        db.getReference("devices/$addr/online").setValue(false)
    }

    /** Viewer side: create a session and drop a request into the host's inbox. */
    suspend fun startRequest(ctx: Context, host: String): String {
        val me = ensureAddress(ctx)
        if (me == host) throw UserMessage("That is this device's own address.")
        val uid = ensureSignedIn()
        val hostSnap = db.getReference("devices/$host").get().await()
        val hostUid = hostSnap.child("uid").getValue(String::class.java)
            ?: throw UserMessage("No device found with address ${com.remoteview.lite.formatAddress(host)}.")
        val ref = db.getReference("sessions").push()
        val sid = ref.key!!
        ref.setValue(
            mapOf(
                "viewer" to me, "viewerUid" to uid, "host" to host, "hostUid" to hostUid,
                "status" to "pending", "ts" to ServerValue.TIMESTAMP
            )
        ).await()
        db.getReference("requests/$host/$sid").setValue(
            mapOf("from" to me, "fromUid" to uid, "fromName" to deviceName(), "ts" to ServerValue.TIMESTAMP)
        ).await()
        return sid
    }
}

/** Signalling channel for one session (SDP + ICE exchange + status). */
class SessionChannel(sid: String, private val isHost: Boolean) {
    private val ref = Signaling.db.getReference("sessions/$sid")
    private val removers = mutableListOf<() -> Unit>()

    fun setStatus(status: String) = ref.child("status").setValue(status)

    /** Deleting the session node is how either side ends a session. */
    fun end() = ref.removeValue()

    fun sendSdp(sdp: SessionDescription) {
        ref.child(if (isHost) "offer" else "answer")
            .setValue(mapOf("type" to sdp.type.canonicalForm(), "sdp" to sdp.description))
    }

    fun sendIce(c: IceCandidate) {
        ref.child(if (isHost) "hostIce" else "viewerIce").push()
            .setValue(mapOf("sdpMid" to c.sdpMid, "sdpMLineIndex" to c.sdpMLineIndex, "sdp" to c.sdp))
    }

    /** Called with null when the session node is deleted (= ended). */
    fun onStatus(cb: (String?) -> Unit) {
        val q = ref.child("status")
        val l = object : ValueEventListener {
            override fun onDataChange(s: DataSnapshot) = cb(s.getValue(String::class.java))
            override fun onCancelled(e: DatabaseError) = cb(null)
        }
        q.addValueEventListener(l)
        removers += { q.removeEventListener(l) }
    }

    fun onRemoteSdp(cb: (SessionDescription) -> Unit) {
        val q = ref.child(if (isHost) "answer" else "offer")
        val l = object : ValueEventListener {
            override fun onDataChange(s: DataSnapshot) {
                val type = s.child("type").getValue(String::class.java) ?: return
                val sdp = s.child("sdp").getValue(String::class.java) ?: return
                cb(SessionDescription(SessionDescription.Type.fromCanonicalForm(type), sdp))
            }
            override fun onCancelled(e: DatabaseError) {}
        }
        q.addValueEventListener(l)
        removers += { q.removeEventListener(l) }
    }

    fun onRemoteIce(cb: (IceCandidate) -> Unit) {
        val q = ref.child(if (isHost) "viewerIce" else "hostIce")
        val l = object : ChildEventListener {
            override fun onChildAdded(s: DataSnapshot, prev: String?) {
                val sdp = s.child("sdp").getValue(String::class.java) ?: return
                val mid = s.child("sdpMid").getValue(String::class.java)
                val idx = s.child("sdpMLineIndex").getValue(Int::class.java) ?: 0
                cb(IceCandidate(mid, idx, sdp))
            }
            override fun onChildChanged(s: DataSnapshot, prev: String?) {}
            override fun onChildRemoved(s: DataSnapshot) {}
            override fun onChildMoved(s: DataSnapshot, prev: String?) {}
            override fun onCancelled(e: DatabaseError) {}
        }
        q.addChildEventListener(l)
        removers += { q.removeEventListener(l) }
    }

    fun close() {
        removers.forEach { runCatching { it() } }
        removers.clear()
    }
}
