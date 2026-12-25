package go.visitor.uno

import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.Looper
import android.util.Base64
import org.eclipse.paho.client.mqttv3.*
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.*
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

data class Person(val id: String, val name: String, val pfp: String)
data class Msg(val name: String, val pfp: String, val text: String)

/** One room. Signaling and chat go through a public MQTT broker, AES-encrypted with a key from the code.
 *  Video goes over WebRTC. Everything here runs on the main thread. */
object Room {
    private const val BROKER = "ssl://broker.hivemq.com:8883"
    private val main = Handler(Looper.getMainLooper())
    lateinit var app: Context
    val egl: EglBase by lazy { EglBase.create() }
    private val factory: PeerConnectionFactory by lazy {
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(app).createInitializationOptions())
        PeerConnectionFactory.builder()
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(egl.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext))
            .createPeerConnectionFactory()
    }

    var code = ""; var isHost = false; var live = false; var hostName = ""; var unread = 0
    var onChange: () -> Unit = {}
    var onChat: (Msg) -> Unit = {}
    var overlayChat: (Msg) -> Unit = {}
    var onClosed: (String) -> Unit = {}
    val guests = LinkedHashMap<String, Person>()
    val chat = ArrayList<Msg>()
    var track: VideoTrack? = null

    private val me = UUID.randomUUID().toString()
    private var myName = ""; private var myPfp = ""; private var hostId = ""; private var topic = ""
    private var key: SecretKeySpec? = null
    private var mqtt: MqttAsyncClient? = null
    private val peers = HashMap<String, PeerConnection>()
    private val banned = HashSet<String>()
    private var capturer: VideoCapturer? = null
    private var source: VideoSource? = null
    private var helper: SurfaceTextureHelper? = null

    private val knock = object : Runnable {
        override fun run() {
            if (key != null && !isHost && hostId.isEmpty()) { send("join"); main.postDelayed(this, 3000) }
        }
    }

    fun newCode() = (1..9).map { SecureRandom().nextInt(10) }.joinToString("")

    fun open(room: String, host: Boolean, name: String, pfp: String) {
        close()
        code = room; isHost = host; myName = name; myPfp = pfp; hostName = if (host) name else ""
        val spec = PBEKeySpec(room.toCharArray(), "go.visitor.uno".toByteArray(), 60000, 256)
        val raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        key = SecretKeySpec(raw, "AES")
        topic = "visitor/" + MessageDigest.getInstance("SHA-256").digest(raw).take(16).joinToString("") { "%02x".format(it) }
        val client = MqttAsyncClient(BROKER, "v" + me.take(18), MemoryPersistence())
        mqtt = client
        client.setCallback(object : MqttCallbackExtended {
            override fun connectComplete(again: Boolean, uri: String) {
                client.subscribe(topic, 1, null, object : IMqttActionListener {
                    override fun onSuccess(t: IMqttToken?) { main.post { if (isHost) roster() else { hostId = ""; main.removeCallbacks(knock); knock.run() } } }
                    override fun onFailure(t: IMqttToken?, e: Throwable?) {}
                })
            }
            override fun connectionLost(e: Throwable?) {}
            override fun deliveryComplete(t: IMqttDeliveryToken?) {}
            override fun messageArrived(t: String, m: MqttMessage) {
                val json = try { JSONObject(String(crypt(false, m.payload))) } catch (e: Exception) { return }
                main.post { if (mqtt === client) receive(json) }
            }
        })
        val options = MqttConnectOptions().apply {
            isAutomaticReconnect = true
            setWill(topic, crypt(true, JSONObject().put("t", "leave").put("from", me).toString().toByteArray()), 1, false)
        }
        client.connect(options, null, object : IMqttActionListener {
            override fun onSuccess(t: IMqttToken?) {}
            override fun onFailure(t: IMqttToken?, e: Throwable?) { main.post { onClosed("Couldn't reach the server. Check your internet.") } }
        })
    }

    private fun crypt(encrypt: Boolean, data: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val iv = if (encrypt) ByteArray(12).also { SecureRandom().nextBytes(it) } else data.copyOf(12)
        cipher.init(if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        return if (encrypt) iv + cipher.doFinal(data) else cipher.doFinal(data, 12, data.size - 12)
    }

    private fun send(type: String, to: String = "", body: JSONObject = JSONObject()) {
        val client = mqtt ?: return
        body.put("t", type).put("from", me).put("to", to).put("name", myName).put("pfp", myPfp)
        try { client.publish(topic, crypt(true, body.toString().toByteArray()), 1, false) } catch (_: MqttException) {}
    }

    private fun roster() {
        val list = JSONArray()
        guests.values.forEach { list.put(JSONObject().put("id", it.id).put("name", it.name).put("pfp", it.pfp)) }
        send("roster", body = JSONObject().put("list", list).put("live", live))
        onChange()
    }

    private fun receive(j: JSONObject) {
        val from = j.getString("from")
        val to = j.optString("to")
        if (from == me || (to.isNotEmpty() && to != me)) return
        when (j.getString("t")) {
            "join" -> if (isHost) {
                if (from in banned) send("bye", from) else {
                    val fresh = guests.put(from, Person(from, j.getString("name"), j.getString("pfp"))) == null
                    roster()
                    if (live && fresh) call(from)
                }
            }
            "roster" -> if (!isHost) {
                hostId = from; hostName = j.getString("name"); live = j.getBoolean("live")
                if (!live) dropPeers()
                guests.clear()
                val list = j.getJSONArray("list")
                for (i in 0 until list.length()) list.getJSONObject(i).let {
                    guests[it.getString("id")] = Person(it.getString("id"), it.getString("name"), it.getString("pfp"))
                }
                onChange()
            }
            "leave" -> if (isHost) {
                peers.remove(from)?.dispose()
                if (guests.remove(from) != null) roster()
            } else if (from == hostId) { close(); onClosed("The host left.") }
            "bye" -> if (from == hostId) { close(); onClosed("Farewell! The host ended your visit.") }
            "chat" -> {
                val msg = Msg(j.getString("name"), j.getString("pfp"), j.getString("text"))
                add(msg); overlayChat(msg)
            }
            "offer" -> if (from == hostId) {
                peers.remove(from)?.dispose()
                val pc = peer(from)
                pc.setRemoteDescription(Sdp(), SessionDescription(SessionDescription.Type.OFFER, j.getString("sdp")))
                pc.createAnswer(Sdp { answer ->
                    pc.setLocalDescription(Sdp(set = { main.post { send("answer", from, JSONObject().put("sdp", answer.description)) } }), answer)
                }, MediaConstraints())
            }
            "answer" -> peers[from]?.setRemoteDescription(Sdp(), SessionDescription(SessionDescription.Type.ANSWER, j.getString("sdp")))
            "ice" -> peers[from]?.addIceCandidate(IceCandidate(j.getString("mid"), j.getInt("line"), j.getString("c")))
        }
    }

    private fun add(msg: Msg) { chat.add(msg); unread++; onChat(msg); onChange() }

    fun say(text: String) {
        if (text.isBlank()) return
        send("chat", body = JSONObject().put("text", text.take(300)))
        add(Msg(myName, myPfp, text.take(300))); unread = 0; onChange()
    }

    fun kick(id: String) {
        banned.add(id); send("bye", id); peers.remove(id)?.dispose(); guests.remove(id); roster()
    }

    private fun peer(id: String): PeerConnection {
        val ice = listOf("stun:stun.l.google.com:19302", "stun:stun.cloudflare.com:3478")
            .map { PeerConnection.IceServer.builder(it).createIceServer() }
        val config = PeerConnection.RTCConfiguration(ice).apply { sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN }
        val pc = factory.createPeerConnection(config, object : PeerConnection.Observer {
            override fun onIceCandidate(c: IceCandidate) {
                main.post { send("ice", id, JSONObject().put("mid", c.sdpMid).put("line", c.sdpMLineIndex).put("c", c.sdp)) }
            }
            override fun onAddTrack(r: RtpReceiver, s: Array<out MediaStream>) {
                main.post { track = r.track() as? VideoTrack; onChange() }
            }
            override fun onSignalingChange(s: PeerConnection.SignalingState?) {}
            override fun onIceConnectionChange(s: PeerConnection.IceConnectionState?) {}
            override fun onIceConnectionReceivingChange(b: Boolean) {}
            override fun onIceGatheringChange(s: PeerConnection.IceGatheringState?) {}
            override fun onIceCandidatesRemoved(c: Array<out IceCandidate>?) {}
            override fun onAddStream(s: MediaStream?) {}
            override fun onRemoveStream(s: MediaStream?) {}
            override fun onDataChannel(d: DataChannel?) {}
            override fun onRenegotiationNeeded() {}
        })!!
        peers[id] = pc
        return pc
    }

    private fun call(id: String) {
        val video = track ?: return
        peers.remove(id)?.dispose()
        val pc = peer(id)
        pc.addTrack(video, listOf("screen"))
        pc.createOffer(Sdp { offer ->
            pc.setLocalDescription(Sdp(set = { main.post { send("offer", id, JSONObject().put("sdp", offer.description)) } }), offer)
        }, MediaConstraints())
    }

    fun startShow(permission: Intent) {
        if (!isHost || live) return
        val metrics = app.resources.displayMetrics
        val scale = 1280f / maxOf(metrics.widthPixels, metrics.heightPixels)
        val screen = ScreenCapturerAndroid(permission, object : MediaProjection.Callback() {
            override fun onStop() { main.post { stopShow() } }
        })
        val src = factory.createVideoSource(true)
        helper = SurfaceTextureHelper.create("capture", egl.eglBaseContext)
        screen.initialize(helper, app, src.capturerObserver)
        screen.startCapture((metrics.widthPixels * scale).toInt() / 2 * 2, (metrics.heightPixels * scale).toInt() / 2 * 2, 24)
        capturer = screen; source = src
        track = factory.createVideoTrack("screen", src)
        live = true
        guests.keys.forEach { call(it) }
        roster()
    }

    fun stopShow() {
        if (!isHost || !live) return
        live = false
        dropPeers()
        capturer?.stopCapture(); capturer?.dispose(); source?.dispose(); helper?.dispose()
        capturer = null; source = null; helper = null
        app.stopService(Intent(app, LiveService::class.java))
        roster()
    }

    private fun dropPeers() {
        val old = track
        track = null
        onChange() // lets the screen detach before the track is freed
        peers.values.forEach { it.dispose() }
        peers.clear()
        if (isHost) old?.dispose()
    }

    fun close() {
        val client = mqtt ?: return
        if (isHost) stopShow()
        send("leave")
        mqtt = null
        dropPeers()
        try { client.disconnect() } catch (_: MqttException) {}
        main.removeCallbacks(knock)
        guests.clear(); chat.clear(); banned.clear(); hostId = ""; live = false; unread = 0; key = null
    }

    private class Sdp(val set: () -> Unit = {}, val made: (SessionDescription) -> Unit = {}) : SdpObserver {
        override fun onCreateSuccess(d: SessionDescription) = made(d)
        override fun onSetSuccess() = set()
        override fun onCreateFailure(e: String?) {}
        override fun onSetFailure(e: String?) {}
    }
}
