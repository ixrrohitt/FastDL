package app.dl
import android.content.Context
import android.net.Uri
import java.io.FileInputStream
import java.net.*
import kotlin.concurrent.thread

/** Serves ONE local file to phones on the same Wi-Fi/hotspot. Range requests mean they pull only what they play. */
object Share {
    private var server: ServerSocket? = null
    private var file = ""
    private var path = ""
    private var started = 0L

    /** Public address if a tunnel is available, otherwise the Wi-Fi address. "" means not ready yet. */
    fun serve(c: Context, uri: String): String {
        if (uri != file || server == null) {
            stop()
            val s = runCatching { ServerSocket(8765) }.getOrElse { ServerSocket(0) }
            val route = "/fdl/" + java.util.UUID.randomUUID().toString().replace("-", "")
            server = s; file = uri; path = route; started = System.currentTimeMillis()
            val app = c.applicationContext
            thread {
                while (!s.isClosed) {
                    val client = runCatching { s.accept() }.getOrNull() ?: break
                    thread { runCatching { client.use { answer(app, Uri.parse(uri), route, it) } } }
                }
            }
        }
        val port = server!!.localPort
        val manual = c.getSharedPreferences("party", 0).getString("public", "").orEmpty()
        if (manual.isNotEmpty()) return manual + path
        val free = !(Send.running && Send.far)
        if (free) Tunnel.start(c.applicationContext, port)
        if (free) Tunnel.url?.let { return it + path }
        if (free && Tunnel.alive && System.currentTimeMillis() - started < 30_000) return ""
        val ip = NetworkInterface.getNetworkInterfaces().toList()
            .filter { n -> n.isUp && listOf("wlan", "swlan", "ap").any { n.name.startsWith(it) } }
            .flatMap { it.inetAddresses.toList() }.firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress ?: return ""
        return "http://$ip:$port$path"
    }

    private fun answer(c: Context, uri: Uri, path: String, s: Socket) {
        s.soTimeout = 15000
        val input = s.getInputStream().bufferedReader()
        val first = input.readLine() ?: return
        var range: MatchResult? = null
        while (true) {
            val l = input.readLine()
            if (l.isNullOrEmpty()) break
            if (l.startsWith("Range:", true)) range = Regex("bytes=(\\d+)-(\\d*)").find(l)
        }
        val out = s.getOutputStream()
        if (first.split(' ').getOrNull(1) != path) return out.write("HTTP/1.1 404 Not Found\r\nConnection: close\r\n\r\n".toByteArray())
        c.contentResolver.openFileDescriptor(uri, "r")?.use { fd ->
            val size = fd.statSize
            val from = range?.groupValues?.get(1)?.toLong() ?: 0L
            val to = minOf(range?.groupValues?.get(2)?.toLongOrNull() ?: (size - 1), size - 1)
            if (from > to) return out.write("HTTP/1.1 416 Range Not Satisfiable\r\nConnection: close\r\n\r\n".toByteArray())
            val status = if (range == null) "200 OK" else "206 Partial Content\r\nContent-Range: bytes $from-$to/$size"
            out.write("HTTP/1.1 $status\r\nAccept-Ranges: bytes\r\nContent-Length: ${to - from + 1}\r\nContent-Type: application/octet-stream\r\nConnection: close\r\n\r\n".toByteArray())
            FileInputStream(fd.fileDescriptor).use { f ->
                f.channel.position(from)
                val b = ByteArray(1 shl 16)
                var left = to - from + 1
                while (left > 0) { val n = f.read(b, 0, minOf(left, b.size.toLong()).toInt()); if (n < 0) break; out.write(b, 0, n); left -= n }
            }
        }
    }

    fun stop() { val had = server != null; runCatching { server?.close() }; server = null; file = ""; if (had && !(Send.running && Send.far)) Tunnel.stop() }
}
