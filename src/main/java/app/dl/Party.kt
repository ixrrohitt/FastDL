package app.dl
import android.os.*
import org.eclipse.paho.client.mqttv3.*
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import org.json.*
import java.util.concurrent.Executors

/** Watch party room over public MQTT relays. The first digit of a room code says which relay it lives on. */
object Party {
    private val relays = listOf("wss://broker.emqx.io:8084/mqtt", "wss://broker.hivemq.com:8884/mqtt", "ssl://broker.emqx.io:8883", "ssl://broker.hivemq.com:8883",
        "tcp://broker.emqx.io:1883", "tcp://broker.hivemq.com:1883", "ws://broker.hivemq.com:8000/mqtt")
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val id = java.util.UUID.randomUUID().toString().take(8)
    private var client: MqttClient? = null
    private var video = JSONObject()
    private var session = 0
    var error = ""
    var screen: android.app.Activity? = null
    var opened = ""
    var code = ""; var owner = false; var name = "Dost"
    var connected = false; var approved = false; var autoApprove = false; var guestControl = true
    val members = LinkedHashMap<String, String>()
    val pending = LinkedHashMap<String, String>()
    private val removed = HashSet<String>()
    var onMessage: ((JSONObject) -> Unit)? = null
    var last: JSONObject? = null
    val active get() = code.isNotEmpty()

    fun start(room: String, isOwner: Boolean, fail: (String) -> Unit) {
        leave(); error = ""; code = room; owner = isOwner; approved = isOwner
        val mine = session
        io.execute {
            val why = StringBuilder()
            val order = if (isOwner) relays.indices.toList() else listOfNotNull(room.firstOrNull()?.digitToIntOrNull()?.takeIf { it in relays.indices })
            for (i in order) {
                if (mine != session) return@execute
                try {
                    val full = if (isOwner) "$i$room" else room
                    val c = MqttClient(relays[i], MqttClient.generateClientId(), MemoryPersistence())
                    val listen = "fastdl/$full/" + if (isOwner) "cmd" else "state"
                    c.setCallback(object : MqttCallbackExtended {
                        override fun connectComplete(again: Boolean, uri: String) { if (again) io.execute { runCatching { c.subscribe(listen) } } }
                        override fun connectionLost(e: Throwable?) {}
                        override fun deliveryComplete(t: IMqttDeliveryToken?) {}
                        override fun messageArrived(topic: String, m: MqttMessage) {
                            val j = runCatching { JSONObject(String(m.payload)) }.getOrNull() ?: return
                            main.post { if (mine == session) receive(j) }
                        }
                    })
                    c.connect(MqttConnectOptions().apply { isAutomaticReconnect = true; connectionTimeout = 8 })
                    c.subscribe(listen)
                    main.post { if (mine == session) { client = c; code = full; connected = true; if (isOwner) publish() else hello() } else io.execute { runCatching { c.disconnect() } } }
                    return@execute
                } catch (e: Exception) { why.append(relays[i]).append("\n  ").append(e.cause ?: e).append("\n") }
            }
            main.post { if (mine == session) { leave(); error = why.toString().ifEmpty { "Room code galat hai" }; fail("Server se connect nahi hua") } }
        }
    }

    /** A guest keeps knocking until the host lets them in. */
    private fun hello() {
        if (owner || !active || approved) return
        push(JSONObject().put("hello", true))
        main.postDelayed({ hello() }, 4000)
    }

    private fun receive(j: JSONObject) {
        if (owner) {
            val who = j.optString("id")
            if (who.isEmpty() || who in removed) return publish()
            if (j.optBoolean("bye")) { members.remove(who); pending.remove(who); return publish() }
            if (j.optBoolean("hello")) {
                if (who !in members) (if (autoApprove) members else pending)[who] = j.optString("by", "Dost")
                return publish()
            }
            if (who in members && guestControl) onMessage?.invoke(j) else publish()
        } else {
            if (j.optJSONArray("no")?.toString()?.contains("\"$id\"") == true) return leave()
            approved = j.optJSONObject("in")?.has(id) == true
            members.clear()
            j.optJSONObject("in")?.let { o -> o.keys().forEach { members[it] = o.getString(it) } }
            guestControl = j.optBoolean("control", true)
            if (!approved) return
            last = j
            val link = j.optString("page")
            if (link.isEmpty()) opened = ""
            val player = onMessage
            val here = screen
            if (player != null) { if (link.isNotEmpty()) opened = link; player(j) }
            else if (link.isNotEmpty() && link != opened && here != null) {
                opened = link; PlayerActivity.list = emptyList(); PlayerActivity.page = ""
                here.startActivity(android.content.Intent(here, PlayerActivity::class.java))
            }
        }
    }

    fun approve(who: String) { members[who] = pending.remove(who) ?: return; publish() }
    fun remove(who: String) { members.remove(who); pending.remove(who); removed.add(who); publish() }

    fun publish() {
        if (!owner) return
        val j = JSONObject(video.toString()).put("in", JSONObject(members as Map<*, *>)).put("no", JSONArray(removed.toList())).put("control", guestControl).put("host", name)
        push(j, true)
    }

    fun send(j: JSONObject) {
        if (owner) { video = j; publish() } else if (approved && guestControl) push(j)
    }

    private fun push(j: JSONObject, keep: Boolean = false) {
        val topic = "fastdl/$code/" + if (owner) "state" else "cmd"
        val data = j.put("id", if (owner) "" else id).put("by", name).toString().toByteArray()
        val c = client ?: return
        io.execute { runCatching { c.publish(topic, data, 0, keep) } }
    }

    fun leave() {
        val c = client; val wasOwner = owner; val room = code
        if (c != null && !wasOwner) push(JSONObject().put("bye", true))
        session++; opened = ""; client = null; code = ""; owner = false; connected = false; approved = false; last = null; video = JSONObject()
        members.clear(); pending.clear(); removed.clear()
        io.execute { runCatching { if (wasOwner) c?.publish("fastdl/$room/state", ByteArray(0), 0, true); c?.disconnect() } }
    }
}
