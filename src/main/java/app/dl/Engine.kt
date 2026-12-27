package app.dl
import android.app.*
import android.content.*
import android.media.*
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import java.io.*
import java.net.*
import java.nio.ByteBuffer
import java.util.concurrent.*
import java.util.concurrent.atomic.*
import org.json.JSONArray
import org.json.JSONObject
import kotlin.concurrent.thread

object Engine {
    private const val CHUNK = 4L shl 20
    val active = AtomicInteger()

    fun open(url: String, h: Map<String, String>, range: String? = null) =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000; readTimeout = 30000
            h.forEach { setRequestProperty(it.key, it.value) }
            setRequestProperty("Accept-Encoding", "identity")
            range?.let { setRequestProperty("Range", it) }
        }

    val tasks = CopyOnWriteArrayList<Task>()

    fun fetch(t: Task, url: String, out: File, part: Int, threads: Int = 8) {
        if (url.endsWith("#hls")) return Hls.fetch(t, url, out)
        val probe = open(url, t.h, "bytes=0-0")
        val total = if (probe.responseCode == 206) probe.getHeaderField("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: -1L else -1L
        probe.disconnect()
        if (total <= 0) {
            val c = open(url, t.h)
            check(c.responseCode == 200) { "HTTP ${c.responseCode}" }
            t.total = c.contentLengthLong; t.done.set(0)
            c.inputStream.use { i -> out.outputStream().use { o ->
                val b = ByteArray(1 shl 16)
                while (!t.stop) { val n = i.read(b); if (n < 0) break; o.write(b, 0, n); t.done.addAndGet(n.toLong()) }
            } }
            check(!t.stop && (t.total < 0 || t.done.get() == t.total)) { "Incomplete" }
            return
        }
        val have = t.chunks[part]
        if (out.length() != total) have.clear()
        RandomAccessFile(out, "rw").use { it.setLength(total) }
        t.total = total; t.done.set(have.sumOf { minOf(CHUNK, total - it) })
        val queue = ConcurrentLinkedQueue((0L until total step CHUNK).filter { it !in have })
        // how far each started chunk has been written, shared by every connection working on it
        val reach = ConcurrentHashMap<Long, AtomicLong>()
        val failed = AtomicBoolean()
        val pool = Executors.newFixedThreadPool(threads)
        try {
            List(threads) { pool.submit {
                RandomAccessFile(out, "rw").use { f ->
                    val b = ByteArray(1 shl 16)
                    while (!failed.get() && !t.stop) {
                        // untouched chunks first; after that, help finish the one with the most left
                        val start = queue.poll() ?: reach.entries.filter { it.key !in have }
                            .maxByOrNull { minOf(it.key + CHUNK, total) - it.value.get() }?.key ?: break
                        val end = minOf(start + CHUNK, total) - 1
                        val mark = reach.getOrPut(start) { AtomicLong(start) }
                        var tries = 0
                        while (mark.get() <= end && !failed.get() && !t.stop) try {
                            var pos = mark.get()
                            val c = open(url, t.h, "bytes=$pos-$end")
                            c.readTimeout = 10000
                            if (c.responseCode != 206) {
                                if (c.responseCode == 429) Thread.sleep(c.getHeaderFieldInt("Retry-After", 5).coerceIn(1, 60) * 1000L)
                                throw IOException("HTTP ${c.responseCode}")
                            }
                            var slow = false
                            var since = SystemClock.elapsedRealtime()
                            var got = 0L
                            c.inputStream.use { i ->
                                while (pos <= end && mark.get() <= end && !t.stop && !slow) {
                                    val n = i.read(b, 0, minOf(b.size.toLong(), end - pos + 1).toInt())
                                    if (n < 0) break
                                    f.seek(pos); f.write(b, 0, n); pos += n
                                    val reached = pos
                                    val before = mark.getAndUpdate { maxOf(it, reached) }
                                    if (reached > before) t.done.addAndGet(reached - before)
                                    got += n
                                    val now = SystemClock.elapsedRealtime()
                                    // under 20 KB/s for 6 s: drop this connection and open a fresh one
                                    if (now - since > 6000) { slow = got < 120_000; since = now; got = 0 }
                                }
                            }
                            if (!slow && pos <= end && mark.get() <= end && !t.stop) throw IOException("Connection closed")
                        } catch (e: Exception) {
                            if (mark.get() > end) break
                            val dead = listOf("403", "404", "410").any { "HTTP $it" == e.message }
                            if (++tries > (if (dead) 2 else 12)) { failed.set(true); throw e }
                            Thread.sleep(minOf(500L * tries, 4000L))
                        }
                        if (mark.get() > end && have.add(start)) t.save()
                    }
                }
            } }.forEach { it.get() }
        } finally { failed.set(true); pool.shutdown(); pool.awaitTermination(1, TimeUnit.MINUTES) }
        check(!t.stop) { "Paused" }
    }

    @Suppress("DEPRECATION")
    fun builder(c: Context) = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(c, "dl") else Notification.Builder(c)

    fun start(c: Context, i: Intent) { runCatching { if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i) } }

    @Suppress("DEPRECATION")
    fun save(c: Context, src: File, name: String, mime: String): Uri {
        if (Build.VERSION.SDK_INT >= 29) {
            val cr = c.contentResolver
            val v = ContentValues().apply { put("_display_name", name); put("mime_type", mime); put("is_pending", 1) }
            val uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)!!
            try {
                cr.openOutputStream(uri)!!.use { o -> src.inputStream().use { it.copyTo(o, 1 shl 20) } }
                cr.update(uri, ContentValues().apply { put("is_pending", 0) }, null, null)
            } catch (e: Exception) { cr.delete(uri, null, null); throw e }
            return uri
        }
        val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).apply { mkdirs() }
        var f = File(dir, name)
        if (f.exists()) f = File(dir, "${System.currentTimeMillis()}-$name")
        src.copyTo(f)
        MediaScannerConnection.scanFile(c, arrayOf(f.path), arrayOf(mime), null)
        return androidx.core.content.FileProvider.getUriForFile(c, "${c.packageName}.files", f)
    }

    private fun mux(t: Task, video: File, audios: List<Pair<String, File>>, out: File, webm: Boolean) {
        val m = MediaMuxer(out.path, if (webm) MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM else MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val src = (listOf(video) + audios.map { it.second }).map { f -> MediaExtractor().apply { setDataSource(f.path); selectTrack(0) } }
        try {
            val ids = src.mapIndexed { k, x -> m.addTrack(x.getTrackFormat(0).also { if (k > 0 && audios[k - 1].first.isNotEmpty()) it.setString(MediaFormat.KEY_LANGUAGE, audios[k - 1].first.take(3).lowercase()) }) }
            m.start()
            val buf = ByteBuffer.allocateDirect(8 shl 20)
            val info = MediaCodec.BufferInfo()
            t.done.set(0); t.total = video.length() + audios.sumOf { it.second.length() }
            val left = src.indices.toMutableList()
            while (left.isNotEmpty()) {
                check(!t.stop) { "Paused" }
                val k = left.minByOrNull { src[it].sampleTime }!!
                val x = src[k]
                val n = x.readSampleData(buf, 0)
                if (n >= 0) {
                    val key = if (x.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                    info.set(0, n, x.sampleTime, key)
                    m.writeSampleData(ids[k], buf, info)
                    t.done.addAndGet(n.toLong())
                }
                if (n < 0 || !x.advance()) left.remove(k)
            }
            m.stop()
        } finally { src.forEach { it.release() }; m.release() }
    }

    fun download(ctx: Context, name: String, url: String, h: Map<String, String>, audio: String? = null, onSaved: (Uri) -> Unit = {}) {
        val t = Task(name, url, h, audio, onSaved)
        tasks.add(0, t); store(ctx.applicationContext); run(ctx.applicationContext, t)
        android.widget.Toast.makeText(ctx, "Download shuru. Downloads screen dekho", android.widget.Toast.LENGTH_SHORT).show()
    }

    @Synchronized fun store(c: Context) {
        val a = JSONArray()
        tasks.filter { it.state != "Complete" }.forEach { t ->
            a.put(JSONObject().put("id", t.id).put("name", t.name).put("url", t.url).put("audio", t.audio ?: "")
                .put("h", JSONObject(t.h)).put("done", t.done.get()).put("total", t.total)
                .put("c", JSONArray(t.chunks.map { JSONArray(it.toList()) })))
        }
        c.getSharedPreferences("tasks", Context.MODE_PRIVATE).edit().putString("list", a.toString()).apply()
    }

    fun restore(c: Context) = runCatching {
        val a = JSONArray(c.getSharedPreferences("tasks", Context.MODE_PRIVATE).getString("list", "[]"))
        for (i in 0 until a.length()) {
            val j = a.getJSONObject(i)
            val h = j.getJSONObject("h")
            val t = Task(j.getString("name"), j.getString("url"), h.keys().asSequence().associateWith { h.getString(it) },
                j.getString("audio").ifEmpty { null }, {}, j.getLong("id"))
            t.done.set(j.getLong("done")); t.total = j.getLong("total"); t.state = "Paused"
            j.optJSONArray("c")?.let { c -> for (p in 0 until c.length()) c.getJSONArray(p).let { x -> for (k in 0 until x.length()) t.chunks[p].add(x.getLong(k)) } }
            tasks.add(t)
        }
    }

    @Synchronized fun remember(c: Context, name: String, uri: Uri, mime: String) {
        val p = c.getSharedPreferences("history", Context.MODE_PRIVATE)
        p.edit().putString("list", (listOf("$name\t$uri\t$mime") + p.getString("list", "")!!.lines().filter { it.isNotEmpty() }).take(100).joinToString("\n")).apply()
    }

    fun tmp(c: Context, t: Task) = List(11) { File(c.filesDir, "${t.id}.$it") } + List(10) { File(c.filesDir, "${t.id}.$it.d") }

    fun run(app: Context, t: Task) {
        if (t.running) return
        t.running = true; t.stop = false; t.state = "Downloading"
        val nm = app.getSystemService(NotificationManager::class.java)
        val nid = (t.id % 100000).toInt() + 2
        fun note(x: String) = nm.notify(nid, builder(app).setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle(t.name).setContentText(x).build())
        val service = Intent(app, Keep::class.java)
        active.incrementAndGet(); start(app, service); note("Downloading")
        val open = PendingIntent.getActivity(app, 0, Intent(app, DownloadsActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val ticker = thread {
            runCatching {
                while (t.running) {
                    Thread.sleep(1000)
                    val pct = if (t.total > 0) (t.done.get() * 100 / t.total).toInt() else 0
                    nm.notify(nid, builder(app).setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle(t.name).setContentText("${t.state} $pct%")
                        .setProgress(100, pct, t.total <= 0).setOnlyAlertOnce(true).setContentIntent(open).build())
                }
            }
        }
        thread {
            val f = tmp(app, t)
            t.save = { store(app) }
            try {
                // flaky networks: retry the whole step a few times, finished chunks are kept
                fun get(u: String, out: File, part: Int) {
                    var n = 0
                    while (true) try { return fetch(t, u, out, part) } catch (e: Exception) { if (t.stop || ++n > 3) throw e; Thread.sleep(3000L * n) }
                }
                get(t.url, f[0], 0)
                var result = f[0]
                if (t.audio != null) {
                    val tracks = t.audio.split('\n').mapIndexed { n, x -> get(x.substringAfter('\t'), f[n + 1], n + 1); x.substringBefore('\t', "") to f[n + 1] }
                    t.state = "Merging"
                    mux(t, f[0], tracks, f[10], t.name.endsWith(".webm")); result = f[10]
                }
                val mime = if (t.name.endsWith(".apk")) "application/vnd.android.package-archive"
                    else if (t.name.endsWith(".ts")) "video/mp2t" else MimeTypeMap.getSingleton().getMimeTypeFromExtension(t.name.substringAfterLast('.').lowercase()) ?: "application/octet-stream"
                val uri = save(app, result, t.name, mime)
                t.uri = uri; t.mime = mime
                synchronized(this) {
                    val p = app.getSharedPreferences("history", Context.MODE_PRIVATE)
                    p.edit().putString("list", (listOf("${t.name}\t$uri\t$mime") + p.getString("list", "")!!.lines().filter { it.isNotEmpty() }).take(100).joinToString("\n")).apply()
                }
                t.state = "Complete"; f.forEach { it.deleteRecursively() }; t.onSaved(uri)
            } catch (e: Exception) {
                t.state = if (t.stop) "Paused" else "Failed: ${e.cause?.message ?: e.message}"
            } finally {
                t.running = false; ticker.interrupt(); ticker.join(); note(t.state)
                if (t.cancelled) f.forEach { it.deleteRecursively() }
                store(app); active.decrementAndGet(); start(app, service)
            }
        }
    }
}

class Task(val name: String, val url: String, val h: Map<String, String>, val audio: String?, val onSaved: (Uri) -> Unit, val id: Long = System.currentTimeMillis()) {
    @Volatile var save: () -> Unit = {}
    val done = AtomicLong()
    val chunks = List(10) { ConcurrentHashMap.newKeySet<Long>() }
    @Volatile var total = 0L
    @Volatile var state = "Downloading"
    @Volatile var stop = false
    @Volatile var cancelled = false
    @Volatile var running = false
    var uri: Uri? = null
    var mime = ""
}

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= 26) getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("dl", "Downloads", NotificationManager.IMPORTANCE_LOW))
        Engine.restore(this)
        registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: Activity) { Party.screen = a }
            override fun onActivityPaused(a: Activity) { if (Party.screen === a) Party.screen = null }
            override fun onActivityCreated(a: Activity, s: Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, s: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
    }
}

class Keep : Service() {
    private var cpu: PowerManager.WakeLock? = null
    private var wifi: android.net.wifi.WifiManager.WifiLock? = null
    @Suppress("DEPRECATION")
    private fun awake(on: Boolean) {
        if (on && cpu == null) {
            cpu = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "fastdl:transfer").apply { acquire(6 * 3600_000L) }
            wifi = (applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager).createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "fastdl").apply { acquire() }
        } else if (!on) {
            cpu?.let { if (it.isHeld) it.release() }; wifi?.let { if (it.isHeld) it.release() }; cpu = null; wifi = null
        }
    }
    override fun onDestroy() { awake(false); super.onDestroy() }
    override fun onTimeout(startId: Int, fgsType: Int) { Engine.tasks.forEach { it.stop = true }; stopSelf() }
    override fun onBind(i: Intent?): IBinder? = null
    override fun onStartCommand(i: Intent?, f: Int, s: Int): Int {
        startForeground(1, Engine.builder(this).setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle("FastDL working").build())
        awake(Engine.active.get() > 0)
        if (Engine.active.get() == 0) stopSelf()
        return START_NOT_STICKY
    }
}
