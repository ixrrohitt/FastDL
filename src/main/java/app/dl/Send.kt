package app.dl
import android.app.*
import android.content.*
import android.net.Uri
import android.os.*
import android.provider.OpenableColumns
import android.widget.*
import org.json.*
import java.io.FileInputStream
import java.net.*
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/** Sends files straight from this phone: an HTTP server, found by code on the local network or by a tunnel link. */
object Send {
    private class Item(val uri: Uri, val name: String, val size: Long)
    private var server: ServerSocket? = null
    private var beacon: DatagramSocket? = null
    private var items = listOf<Item>()
    private var token = ""
    var code = ""; var far = false
    val sent = AtomicLong()
    val running get() = server != null
    val total get() = items.sumOf { it.size }
    val names get() = items.joinToString("\n") { it.name }
    val link get() = Tunnel.url?.let { "$it/s/$token" }

    fun safe(n: String) = n.replace(Regex("[\\\\/:*?\"<>|\\n]"), "_").trimStart('.').takeLast(120).ifEmpty { "file" }

    fun start(c: Context, uris: List<Uri>, faraway: Boolean): String? {
        stop(c)
        val app = c.applicationContext
        items = uris.mapNotNull { u ->
            val name = app.contentResolver.query(u, null, null, null, null)?.use { q -> if (q.moveToFirst()) q.getString(q.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) else null } ?: "file"
            val size = app.contentResolver.openFileDescriptor(u, "r")?.use { it.statSize } ?: -1L
            if (size < 0) null else Item(u, safe(name), size)
        }
        if (items.isEmpty()) return "Ye file seedha bheji nahi ja sakti, pehle phone me save karo"
        token = "fdl-" + java.util.UUID.randomUUID().toString().replace("-", "")
        code = (100000 + java.security.SecureRandom().nextInt(900000)).toString()
        far = faraway; sent.set(0)
        val s = ServerSocket(0); server = s
        thread { while (!s.isClosed) { val cl = runCatching { s.accept() }.getOrNull() ?: break; thread { runCatching { cl.use { answer(app, it) } } } } }
        if (faraway) { Share.stop(); Tunnel.start(app, s.localPort) }
        else thread {
            runCatching {
                val d = DatagramSocket(47613); beacon = d
                val buf = ByteArray(64)
                while (!d.isClosed) {
                    val p = DatagramPacket(buf, buf.size); d.receive(p)
                    if (String(p.data, 0, p.length) == "FDL?$code") "FDL!${s.localPort}:$token".toByteArray().let { d.send(DatagramPacket(it, it.size, p.address, p.port)) }
                }
            }
        }
        Engine.active.incrementAndGet(); Engine.start(app, Intent(app, Keep::class.java))
        return null
    }

    fun stop(c: Context) {
        if (server == null) return
        runCatching { server?.close() }; runCatching { beacon?.close() }; server = null; beacon = null
        if (far) Tunnel.stop()
        Engine.active.decrementAndGet(); Engine.start(c.applicationContext, Intent(c.applicationContext, Keep::class.java))
    }

    private fun answer(c: Context, s: Socket) {
        s.soTimeout = 30000
        val input = s.getInputStream().bufferedReader()
        val path = input.readLine()?.split(' ')?.getOrNull(1)?.substringBefore('?') ?: return
        var range: MatchResult? = null
        while (true) { val l = input.readLine(); if (l.isNullOrEmpty()) break; if (l.startsWith("Range:", true)) range = Regex("bytes=(\\d+)-(\\d*)").find(l) }
        val out = s.getOutputStream()
        fun head(status: String, type: String, length: Long, extra: String = "") =
            out.write("HTTP/1.1 $status\r\nContent-Type: $type\r\nContent-Length: $length\r\nConnection: close\r\n$extra\r\n".toByteArray())
        val base = "/s/$token"
        val item = if (path.startsWith("$base/f/")) path.substringAfterLast('/').toIntOrNull()?.let { items.getOrNull(it) } else null
        if (item != null) c.contentResolver.openFileDescriptor(item.uri, "r")?.use { fd ->
            val from = range?.groupValues?.get(1)?.toLong() ?: 0L
            val to = minOf(range?.groupValues?.get(2)?.toLongOrNull() ?: (item.size - 1), item.size - 1)
            if (from > to) return head("416 Range Not Satisfiable", "text/plain", 0)
            val extra = "Accept-Ranges: bytes\r\nContent-Disposition: attachment; filename*=UTF-8''${Uri.encode(item.name)}\r\n" + if (range != null) "Content-Range: bytes $from-$to/${item.size}\r\n" else ""
            head(if (range == null) "200 OK" else "206 Partial Content", "application/octet-stream", to - from + 1, extra)
            FileInputStream(fd.fileDescriptor).use { f ->
                f.channel.position(from)
                val b = ByteArray(1 shl 18); var left = to - from + 1
                while (left > 0) { val n = f.read(b, 0, minOf(left, b.size.toLong()).toInt()); if (n < 0) break; out.write(b, 0, n); left -= n; sent.addAndGet(n.toLong()) }
            }
        } else if (path == "$base/list") {
            val body = JSONArray(items.map { JSONObject().put("name", it.name).put("size", it.size) }).toString().toByteArray()
            head("200 OK", "application/json", body.size.toLong()); out.write(body)
        } else if (path == base) {
            val rows = items.mapIndexed { i, it -> "<a class=f href='$base/f/$i'>⬇ ${android.text.TextUtils.htmlEncode(it.name)} <small>${it.size / 1048576} MB</small></a>" }.joinToString("")
            val body = ("<!doctype html><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'><title>FastDL</title>" +
                "<style>body{background:#0B0D12;color:#eee;font-family:sans-serif;max-width:480px;margin:auto;padding:20px}a{display:block;padding:16px;margin:10px 0;border-radius:16px;background:#171A27;color:#eee;text-decoration:none;word-break:break-all}a.app{background:#6A5CFF;text-align:center}</style>" +
                "<h2>Tumhare liye files</h2><a class=app id=o href='#'>FastDL app me kholo</a><p>ya browser me download karo:</p>$rows" +
                "<script>o.href='fastdl://get?u='+encodeURIComponent(location.href)</script>").toByteArray()
            head("200 OK", "text/html; charset=utf-8", body.size.toLong()); out.write(body)
        } else head("404 Not Found", "text/plain", 0)
    }

    /** Receiver: show what is coming, then pull every file with the multi-connection engine. */
    fun receive(a: Activity, link: String) {
        val base = link.substringBefore('?').substringBefore('#').trimEnd('/')
        if ("/s/fdl-" !in base) return
        thread {
            val r = runCatching { JSONArray(Engine.open("$base/list", emptyMap()).inputStream.bufferedReader().readText()).let { j -> (0 until j.length()).map { j.getJSONObject(it) } } }
            a.runOnUiThread {
                val files = r.getOrNull()
                if (files == null) { Toast.makeText(a, "Sender se connect nahi hua. Uska app khula hai?", Toast.LENGTH_LONG).show(); return@runOnUiThread }
                val list = files.joinToString("\n") { "${it.getString("name")}  (${it.getLong("size") / 1048576} MB)" }
                AlertDialog.Builder(a).setTitle("${files.size} file receive karein?").setMessage(list).setPositiveButton("Receive") { _, _ ->
                    files.forEachIndexed { i, f -> Engine.download(a, safe(f.getString("name")), "$base/f/$i", emptyMap()) }
                    a.startActivity(Intent(a, DownloadsActivity::class.java))
                }.setNegativeButton("Nahi", null).show()
            }
        }
    }

    /** Shouts the code on every local network; the sender answers with where it is. */
    fun find(code: String): String? = DatagramSocket().use { d ->
        d.broadcast = true; d.soTimeout = 1200
        val msg = "FDL?$code".toByteArray()
        val targets = NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
            .flatMap { it.interfaceAddresses }.mapNotNull { it.broadcast } + InetAddress.getByName("255.255.255.255")
        repeat(5) {
            targets.forEach { t -> runCatching { d.send(DatagramPacket(msg, msg.size, t, 47613)) } }
            val p = DatagramPacket(ByteArray(128), 128)
            if (runCatching { d.receive(p) }.isSuccess) {
                val text = String(p.data, 0, p.length)
                if (text.startsWith("FDL!")) return@use "http://${p.address.hostAddress}:${text.substring(4).substringBefore(':')}/s/${text.substringAfter(':')}"
            }
        }
        null
    }
}

class SendActivity : Activity() {
    private val tick = Handler(Looper.getMainLooper())
    private var faraway = false
    private var shown = ""
    private var live: TextView? = null
    private var last = 0L

    override fun onResume() {
        super.onResume(); shown = ""
        tick.post(object : Runnable {
            override fun run() {
                val state = "${Send.running} ${Send.code} ${Send.link}"
                if (state != shown) { shown = state; draw() }
                val now = Send.sent.get()
                live?.text = "Bheja: ${now / 1048576} / ${Send.total / 1048576} MB  ·  %.1f MB/s".format((now - last).coerceAtLeast(0) / 1048576.0)
                last = now
                tick.postDelayed(this, 1000)
            }
        })
    }
    override fun onPause() { tick.removeCallbacksAndMessages(null); super.onPause() }

    private fun pick() = startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), 9)

    private fun ask(title: String, hint: String, go: (String) -> Unit) {
        val field = input(hint)
        AlertDialog.Builder(this).setTitle(title).setView(padded(field)).setPositiveButton("Receive") { _, _ -> go(field.text.toString().trim()) }.show()
    }

    private fun draw() {
        val page = column()
        live = null
        page.addView(column().apply { background = box("HERO"); addView(text("Sender", 28f, true)); addView(text("Kisi bhi size ki file bhejo", 13f)) })
        fun button(t: String, color: String, go: () -> Unit) = page.addView(pill(t, color, go), gap())
        if (Send.running) {
            page.addView(column().apply {
                background = box("#FFFDF7")
                if (!Send.far) { addView(text("Receiver ko ye code do", 13f)); addView(text(Send.code, 40f, true).apply { letterSpacing = .2f }) }
                else addView(text(Send.link ?: "Public link ban rahi hai… (kuch second)", 15f, true))
                addView(text(Send.names, 12f).apply { alpha = .7f; maxLines = 8 })
                live = text("", 14f); addView(live)
            }, gap())
            if (Send.far) Send.link?.let { l ->
                button("Link copy karo", "#FFD6A5") { copy(l) }
                button("Link dost ko bhejo", "#FFFDF7") { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, l), "Bhejo")) }
            }
            page.addView(text("Dost ka transfer poora hone tak app band mat karo.", 12f).apply { alpha = .6f }, gap())
            button("Sending band karo", "#FFFDF7") { Send.stop(this) }
        } else {
            page.addView(text("Nearby: bina internet, same Wi-Fi ya hotspot", 14f, true), gap())
            button("Bhejo (Send)", "#FFD6A5") { faraway = false; pick() }
            button("Lo (Receive)", "#FFFDF7") {
                ask("Nearby receive", "6 number ka code") { code ->
                    Toast.makeText(this, "Sender dhoondh rahe hain…", Toast.LENGTH_SHORT).show()
                    thread {
                        val found = runCatching { Send.find(code) }.getOrNull()
                        runOnUiThread { if (found == null) Toast.makeText(this, "Nahi mila. Dono ek hi Wi-Fi/hotspot par hain?", Toast.LENGTH_LONG).show() else Send.receive(this, found) }
                    }
                }
            }
            page.addView(text("Far away: internet se, kahin bhi", 14f, true), gap())
            button("Link banakar bhejo", "#BDE0FE") { faraway = true; pick() }
            button("Link se receive karo", "#FFFDF7") { ask("Far away receive", "Link paste karo") { Send.receive(this, it) } }
        }
        setContentView(ScrollView(this).apply { addView(page); setBackgroundColor(PAPER); fitsSystemWindows = true })
    }

    @Deprecated("") override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        if (request != 9 || result != RESULT_OK || data == null) return
        val clip = data.clipData
        val uris = if (clip != null) (0 until clip.itemCount).map { clip.getItemAt(it).uri } else listOfNotNull(data.data)
        Send.start(this, uris, faraway)?.let { Toast.makeText(this, it, Toast.LENGTH_LONG).show() }
    }
}
