package app.dl
import android.app.*
import android.content.Intent
import android.os.*
import android.widget.*
import org.json.JSONObject
import java.io.File
import java.util.zip.*
import kotlin.concurrent.thread

/** url is set for search results; Spotify rows are matched to audio only when needed. */
class Song(val title: String, val artist: String, val secs: Long, var url: String = "")

object Music {
    @Volatile var status = ""
    @Volatile var busy = false
    @Volatile var cancel = false
    @Volatile var paused = false
    val running = java.util.concurrent.ConcurrentHashMap<Int, Task>()
    var title = ""; var index = 0; var total = 0
    fun togglePause() { paused = !paused; if (paused) running.values.forEach { it.stop = true } }
    fun stop() { cancel = true; running.values.forEach { it.stop = true } }

    private fun page(u: String, token: String = "") = Engine.open(u, mapOf("User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/124.0 Safari/537.36") +
        if (token.isEmpty()) emptyMap() else mapOf("Authorization" to "Bearer $token")).run { check(responseCode == 200) { "Spotify HTTP $responseCode" }; inputStream.bufferedReader().use { it.readText() } }

    /** Public playlist/album/track without login: the embed page lists up to 100; its guest token may give the rest. */
    fun spotify(kind: String, id: String): Pair<String, List<Song>> {
        val html = page("https://open.spotify.com/embed/$kind/$id")
        val json = Regex("<script id=\"__NEXT_DATA__\" type=\"application/json\">(.*?)</script>", RegexOption.DOT_MATCHES_ALL).find(html)?.groupValues?.get(1) ?: error("Playlist padh nahi paaye (private ho sakti hai)")
        val state = JSONObject(json).getJSONObject("props").getJSONObject("pageProps").getJSONObject("state")
        val e = state.getJSONObject("data").getJSONObject("entity")
        val name = e.optString("name").ifEmpty { e.optString("title", "Spotify") }
        val rows = e.optJSONArray("trackList")
        var songs = if (rows != null) (0 until rows.length()).map { rows.getJSONObject(it).let { t -> Song(t.optString("title"), t.optString("subtitle"), t.optLong("duration") / 1000) } }
            else listOf(Song(name, e.optJSONArray("artists")?.optJSONObject(0)?.optString("name").orEmpty(), e.optLong("duration") / 1000))
        val token = state.optJSONObject("settings")?.optJSONObject("session")?.optString("accessToken").orEmpty()
        if (kind == "playlist" && songs.size >= 100 && token.isNotEmpty()) runCatching {
            val all = mutableListOf<Song>()
            var next: String? = "https://api.spotify.com/v1/playlists/$id/tracks?limit=100"
            while (next != null) {
                val j = JSONObject(page(next, token))
                val items = j.getJSONArray("items")
                for (i in 0 until items.length()) items.getJSONObject(i).optJSONObject("track")?.let { t ->
                    all.add(Song(t.optString("name"), t.optJSONArray("artists")?.optJSONObject(0)?.optString("name").orEmpty(), t.optLong("duration_ms") / 1000))
                }
                next = if (j.isNull("next")) null else j.getString("next")
            }
            if (all.size > songs.size) songs = all
            Unit
        }
        return name to songs
    }

    private fun words(t: String) = t.replace('\u00a0', ' ').lowercase()
        .replace(Regex("\\((feat|ft|from)[^)]*\\)|\\[[^\\]]*\\]|official|video|audio|lyrical|lyrics"), " ")
        .split(Regex("[^\\p{L}\\p{M}\\p{N}]+")).filter { it.isNotEmpty() }.toSet()

    /** Share of the wanted words that the candidate has. */
    private fun cover(want: Set<String>, got: Set<String>) = if (want.isEmpty()) 0.0 else want.count { it in got }.toDouble() / want.size

    private val versions = listOf("remix", "live", "slowed", "reverb", "sped", "karaoke", "cover", "instrumental", "lofi", "8d", "mashup")

    /** Weighted title/artist/length score, the idea Meld uses. 0 means "not this song". */
    private fun score(want: Song, got: Song): Double {
        val wt = words(want.title.substringBefore(" - "))
        val gt = words(got.title)
        val title = cover(wt, gt)
        val artist = cover(words(want.artist.substringBefore(",")), words("${got.artist} ${got.title}"))
        if (title < 0.65 || (want.artist.isNotEmpty() && artist < 0.5)) return 0.0
        val gap = Math.abs(want.secs - got.secs)
        val length = if (want.secs <= 0 || got.secs <= 0) 0.5 else (1 - (gap - 3).coerceAtLeast(0) / 27.0).coerceAtLeast(0.0)
        val wrong = versions.count { it in gt && it !in words(want.title) }
        return (0.45 * title + 0.30 * artist + 0.20 * length) / 0.95 - 0.25 * wrong
    }

    /** Best audio for a song: a confident match, or nothing rather than a wrong song. */
    fun resolve(s: Song): Q {
        if (s.url.isEmpty()) {
            fun best(q: String) = Tube.search(q).take(10).map { it to score(s, it) }.filter { it.second >= 0.65 }.maxByOrNull { it.second }?.first
            val hit = best("${s.artist.substringBefore(",")} ${s.title}") ?: best(s.title) ?: error("Sahi match nahi mila")
            s.url = hit.url
        }
        val list = Tube.info(s.url).list
        return list.firstOrNull { it.ext == "m4a" } ?: list.first { it.label.startsWith("🎵") }
    }

    private fun clean(t: String) = t.replace(Regex("[\\\\/:*?\"<>|\\n]"), "_").take(70)

    fun download(c: android.content.Context, name: String, songs: List<Song>) {
        if (busy) return
        busy = true; cancel = false; paused = false; title = name; index = 0; total = songs.size; status = "Shuru ho raha hai"
        val app = c.applicationContext
        val service = Intent(app, Keep::class.java)
        val nm = app.getSystemService(NotificationManager::class.java)
        fun note(t: String) { status = t; nm.notify(99991, Engine.builder(app).setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle(name).setContentText(t).setOnlyAlertOnce(true)
            .setContentIntent(PendingIntent.getActivity(app, 0, Intent(app, DownloadsActivity::class.java), PendingIntent.FLAG_IMMUTABLE)).build()) }
        Engine.active.incrementAndGet(); Engine.start(app, service)
        thread {
            val dir = File(app.filesDir, "music").apply { deleteRecursively(); mkdirs() }
            try {
                val missed = StringBuilder()
                val targets = songs.mapIndexed { i, s -> File(dir, "%03d - %s.m4a".format(i + 1, clean("${s.artist} - ${s.title}"))) }
                val tasks = java.util.concurrent.ConcurrentHashMap<Int, Task>()
                val why = java.util.concurrent.ConcurrentHashMap<Int, String>()
                val done = java.util.concurrent.atomic.AtomicInteger()
                var pending = songs.indices.toList()
                // 4 songs at a time; whatever fails goes round again with a fresh link
                for (round in 1..4) {
                    if (pending.isEmpty() || cancel) break
                    if (round > 1) { note("Dobara try ($round/4): ${pending.size} gaane"); Thread.sleep(3000) }
                    val queue = java.util.concurrent.ConcurrentLinkedQueue(pending)
                    val again = java.util.concurrent.ConcurrentLinkedQueue<Int>()
                    val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
                    repeat(4) {
                        pool.execute {
                            while (!cancel) {
                                val i = queue.poll() ?: break
                                while (!cancel) {
                                    while (paused && !cancel) Thread.sleep(300)
                                    try {
                                        val q = resolve(songs[i])
                                        val t = tasks.getOrPut(i) { Task(targets[i].name, q.url, q.h, null, {}) }
                                        t.stop = false; running[i] = t
                                        if (paused || cancel) continue
                                        Engine.fetch(t, q.url, targets[i], 0, 2)
                                        index = done.incrementAndGet()
                                        break
                                    } catch (e: Exception) {
                                        if (paused) continue
                                        why[i] = e.message.orEmpty(); again.add(i); break
                                    } finally { running.remove(i) }
                                }
                            }
                        }
                    }
                    pool.shutdown()
                    while (!pool.awaitTermination(700, java.util.concurrent.TimeUnit.MILLISECONDS))
                        note("${done.get()}/${songs.size} ho gaye  ·  ${running.size} chal rahe" + if (again.size > 0) "  ·  ${again.size} retry honge" else "")
                    pending = again.toList()
                }
                if (cancel) error("Cancel kiya")
                val failed = pending.size
                pending.forEach { targets[it].delete(); missed.appendLine("${songs[it].artist} - ${songs[it].title}: ${why[it]}") }
                check(dir.listFiles().orEmpty().isNotEmpty()) { "Koi gaana download nahi hua" }
                // the zip says which songs are missing
                if (missed.isNotEmpty() && songs.size > 1) File(dir, "missing.txt").writeText(missed.toString())
                val files = dir.listFiles().orEmpty().sortedBy { it.name }
                val out = if (songs.size == 1) files[0] else File(dir, "${clean(name)}.zip").also { zip ->
                    note("ZIP ban rahi hai…")
                    ZipOutputStream(zip.outputStream().buffered()).use { z ->
                        z.setLevel(Deflater.NO_COMPRESSION)
                        files.forEach { f -> z.putNextEntry(ZipEntry(f.name)); f.inputStream().use { it.copyTo(z) }; z.closeEntry(); f.delete() }
                    }
                }
                val mime = if (songs.size == 1) "audio/mp4" else "application/zip"
                Engine.remember(app, out.name, Engine.save(app, out, out.name, mime), mime)
                note("Downloads me save: ${out.name}" + if (failed > 0) "  ·  $failed gaane nahi mile" else "")
            } catch (e: Exception) { note("Fail: ${e.message}") }
            finally { dir.deleteRecursively(); busy = false; running.clear(); Engine.active.decrementAndGet(); Engine.start(app, service) }
        }
    }
}

class MusicActivity : Activity() {
    private val tick = Handler(Looper.getMainLooper())

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        val page = column()
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val query = input("Spotify playlist link, ya gaane ka naam")
        val status = text("", 13f)
        var request = 0
        fun show(name: String, songs: List<Song>) {
            list.removeAllViews()
            list.addView(text("$name  ·  ${songs.size} gaane", 17f, true), gap())
            if (songs.size > 1) list.addView(pill("Sab download karo (ZIP)", "#FFD6A5") { Music.download(this, name, songs) }, gap())
            songs.forEach { song ->
                list.addView(LinearLayout(this).apply {
                    background = box("#FFFDF7"); gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(dp(14), dp(8), dp(8), dp(8))
                    addView(column().apply { setPadding(0, 0, 0, 0); addView(text(song.title, 15f, true)); addView(text("${song.artist}  ·  ${song.secs / 60}:${"%02d".format(song.secs % 60)}", 12f)) }, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(pill("▶", "#FFFDF7") {
                        status.text = "Khul raha hai…"
                        thread {
                            val r = runCatching { Music.resolve(song) }
                            runOnUiThread {
                                status.text = r.exceptionOrNull()?.message.orEmpty()
                                r.getOrNull()?.let { PlayerActivity.list = listOf(it); PlayerActivity.page = song.url; startActivity(Intent(context, PlayerActivity::class.java)) }
                            }
                        }
                    })
                    addView(pill("↓", "#FFD6A5") { Music.download(context, song.title, listOf(song)) }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) })
                }, gap())
            }
        }
        page.addView(text("Music", 26f, true)); page.addView(query)
        val go = pill("Fetch", "#FFD6A5") {
            val q = query.text.toString().trim()
            if (q.isEmpty()) return@pill
            val mine = ++request
            status.text = "La rahe hain…"
            thread {
                val r = runCatching {
                    val m = Regex("spotify\\.com/(?:intl-[\\w-]+/)?(playlist|album|track)/(\\w+)").find(q)
                    if (m != null) Music.spotify(m.groupValues[1], m.groupValues[2]) else "Search: $q" to Tube.search(q)
                }
                runOnUiThread { if (mine == request) { status.text = r.exceptionOrNull()?.message.orEmpty(); r.getOrNull()?.let { show(it.first, it.second) } } }
            }
        }
        page.addView(go, gap())
        page.addView(status, gap())
        val job = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(job)
        page.addView(list)
        setContentView(ScrollView(this).apply { addView(page); setBackgroundColor(PAPER); fitsSystemWindows = true })
        // the progress card exists only while something is downloading
        var card: JobCard? = null
        tick.post(object : Runnable {
            override fun run() {
                if (Music.busy) {
                    if (card == null) card = musicCard().also { job.addView(it.view, gap()); it.view.rise(0) }
                    card?.showMusic()
                } else if (card != null) { card = null; job.removeAllViews(); status.text = Music.status }
                tick.postDelayed(this, 500)
            }
        })
        // a Spotify link sent from another screen is fetched right away
        intent.getStringExtra("q")?.let { query.setText(it); go.performClick() }
    }
    override fun onDestroy() { tick.removeCallbacksAndMessages(null); super.onDestroy() }
}
