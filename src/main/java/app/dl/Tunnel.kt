package app.dl
import android.content.Context
import android.util.Log
import java.io.File
import kotlin.concurrent.thread

/** Runs the bundled cloudflared binary and picks up the public https address it prints. */
object Tunnel {
    private var process: Process? = null
    @Volatile var url: String? = null
    @Volatile var last = ""
    private var target = 0
    @Volatile var alive = false; private set

    @Synchronized fun start(c: Context, port: Int) {
        if (alive && port == target) return
        stop(); target = port
        val bin = File(c.applicationInfo.nativeLibraryDir, "libcloudflared.so")
        if (!bin.exists()) { last = "Is build me tunnel nahi hai: GitHub ka cloudflared step dekho"; return }
        url = null
        runCatching {
            val p = ProcessBuilder(bin.path, "tunnel", "--no-autoupdate", "--url", "http://127.0.0.1:$port")
                .redirectErrorStream(true).apply { environment()["HOME"] = c.filesDir.path }.start()
            process = p; alive = true
            thread {
                var found: String? = null
                runCatching {
                    p.inputStream.bufferedReader().forEachLine { line ->
                        Log.d("FastDL", line)
                        if (" ERR " in line) last = line.substringAfter(" ERR ").take(200)
                        Regex("https://[-a-z0-9]+\\.trycloudflare\\.com").find(line)?.let { found = it.value }
                        // the address only works once a connection to Cloudflare is registered
                        if ("Registered tunnel connection" in line && process === p) url = found
                    }
                }
                if (process === p) { alive = false; url = null }
            }
        }.onFailure { Log.e("FastDL", "tunnel", it) }
    }

    @Synchronized fun stop() { process?.destroy(); process = null; url = null; alive = false }
}
