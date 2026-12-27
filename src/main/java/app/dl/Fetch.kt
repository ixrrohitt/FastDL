package app.dl
import android.app.*
import android.content.*
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.Log
import android.view.View
import android.webkit.*
import android.widget.*
import com.yausername.youtubedl_android.*
import org.json.JSONObject
import java.io.File
import kotlin.concurrent.thread

class Info(val title: String, val list: List<Q>, val thumb: String, val length: String) { val at = System.currentTimeMillis(); var note = ""; var page = "" }
class Q(val label: String, val url: String, val audio: String?, val ext: String, val h: Map<String, String>, val save: Boolean = true, val tracks: List<Pair<String, String>> = emptyList())

val PAPER = Color.parseColor("#0B0D12")
fun Context.box(c: String): GradientDrawable {
    val grad = when (c) { "#FFD6A5" -> "#6A5CFF" to "#A855F7"; "#BDE0FE" -> "#0EA5A4" to "#2563EB"; "#CAFFBF" -> "#F97316" to "#EC4899"; "HERO" -> "#4F46E5" to "#0EA5A4"; else -> "#1B1F2E" to "#171A27" }
    return GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(Color.parseColor(grad.first), Color.parseColor(grad.second))).apply { cornerRadius = 20 * resources.displayMetrics.density }
}
fun View.rise(order: Int) { alpha = 0f; translationY = 40f; animate().alpha(1f).translationY(0f).setStartDelay(minOf(order, 8) * 45L).setDuration(260).start() }
private val faces = HashMap<String, android.graphics.Typeface>()
fun Context.face(bold: Boolean) = faces.getOrPut(if (bold) "medium" else "regular") { android.graphics.Typeface.createFromAsset(assets, if (bold) "medium.ttf" else "regular.ttf") }
fun Context.dp(n: Int) = (n * resources.displayMetrics.density).toInt()
fun Context.text(t: String, size: Float, bold: Boolean = false) = TextView(this).apply { text = t; textSize = size; setTextColor(Color.parseColor("#ECEEF3")); typeface = face(bold) }
fun Context.column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(16), dp(16), dp(16)) }
fun Context.gap() = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
fun Context.input(h: String) = EditText(this).apply { hint = h; typeface = face(false); textSize = 15f; setSingleLine(); background = box("#FFFDF7"); setTextColor(Color.WHITE); setHintTextColor(Color.parseColor("#7A8090")); setPadding(dp(16), dp(16), dp(16), dp(16)); layoutParams = gap() }
fun Context.card(title: String, sub: String, color: String, go: () -> Unit) = column().apply {
    background = box(color); layoutParams = gap()
    addView(text(title, 19f, true)); if (sub.isNotEmpty()) addView(text(sub, 13f))
    setOnClickListener { v -> v.animate().scaleX(.95f).scaleY(.95f).setDuration(70).withEndAction { v.animate().scaleX(1f).scaleY(1f).start(); go() }.start() }
}

object Fetch {
    private var ready = false
    @Volatile private var lastWhy = ""
    private var updated = false
    private val jobs = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.FutureTask<Info>>()
    fun isVideo(u: String) = Regex("youtube\\.com/(watch|shorts/)|youtu\\.be/|instagram\\.com/(reel|p)/|facebook\\.com/.*(videos|reel|watch)|fb\\.watch/").containsMatchIn(u)

    fun ready(u: String) = jobs[Tube.canonical(u)]?.takeIf { it.isDone }?.let { runCatching { it.get() }.getOrNull() }?.takeIf { System.currentTimeMillis() - it.at < 600_000 }

    /** One shared job per link, so a tap joins the fetch the browser already started. */
    fun load(app: Context, link: String): java.util.concurrent.FutureTask<Info> {
        val u = Tube.canonical(link)
        if (jobs[u]?.isDone == true && ready(u) == null) jobs.remove(u)
        val job = java.util.concurrent.FutureTask<Info> {
            extract(app, u)
        }
        return jobs.putIfAbsent(u, job) ?: job.also { thread { it.run() } }
    }

    @Synchronized private fun init(c: Context) { if (!ready) { YoutubeDL.getInstance().init(c); ready = true } }
    @Synchronized private fun update(c: Context, force: Boolean = false): Boolean {
        val p = c.getSharedPreferences("engine", Context.MODE_PRIVATE)
        if (updated || (!force && System.currentTimeMillis() - p.getLong("at", 0) < 43_200_000)) return false
        runCatching { YoutubeDL.getInstance().updateYoutubeDL(c, YoutubeDL.UpdateChannel.NIGHTLY); updated = true; p.edit().putLong("at", System.currentTimeMillis()).apply() }.onFailure { Log.e("FastDL", "update", it) }
        return updated
    }
    fun warm(c: Context) = thread { runCatching { init(c); update(c) } }

    private fun query(c: Context, u: String): Info {
        val r = YoutubeDLRequest(u).addOption("-J").addOption("--no-playlist").addOption("--socket-timeout", "15")
            .addOption("--cache-dir", File(c.cacheDir, "yt-dlp").path)
        val js = File(c.applicationInfo.nativeLibraryDir, "libqjs.so")
        if (js.exists()) r.addOption("--js-runtimes", "quickjs:${js.path}")
        return parse(JSONObject(YoutubeDL.getInstance().execute(r).out)).also { check(it.list.isNotEmpty()) { "Koi downloadable format nahi mila" } }
    }

    /** YouTube uses the fast JVM extractor; yt-dlp is the backup and handles every other site. */
    private fun extract(c: Context, u: String): Info {
        val start = System.currentTimeMillis()
        fun secs() = (System.currentTimeMillis() - start) / 1000
        var why = ""
        lastWhy = ""
        if ("youtube.com" in u || "youtu.be" in u) try {
            return Tube.info(u).also { it.note = "Engine: fast, ${secs()}s" }
        } catch (e: Throwable) {
            Log.e("FastDL", "fast extractor", e)
            why = "\nFast engine error (${secs()}s): ${e.javaClass.simpleName}: ${e.message?.take(300)}"
        }
        lastWhy = why
        init(c)
        val res = try { query(c, u) } catch (e: Exception) { if (update(c, true)) query(c, u) else throw Exception("${e.message}$why") }
        return res.also { it.note = "Engine: backup, ${secs()}s$why" }
    }

    fun run(a: Activity, u: String) {
        if ("/s/fdl-" in u) return Send.receive(a, u)
        if ("open.spotify.com/" in u) return a.startActivity(Intent(a, MusicActivity::class.java).putExtra("q", u))
        ready(u)?.let { it.page = u; return choose(a, it) }
        val msg = a.text("Link check ho raha hai…", 16f).apply { setPadding(a.dp(24), a.dp(24), a.dp(24), a.dp(24)) }
        var cancelled = false
        val clock = a.text("0s", 13f).apply { gravity = android.view.Gravity.CENTER }
        val view = a.column().apply { addView(msg); addView(ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate = true }); addView(clock) }
        val wait = AlertDialog.Builder(a).setView(view).setNegativeButton("Cancel") { _, _ -> cancelled = true }.setCancelable(false).show()
        val began = System.currentTimeMillis()
        clock.post(object : Runnable {
            override fun run() { if (wait.isShowing) { clock.text = "${(System.currentTimeMillis() - began) / 1000}s"; clock.postDelayed(this, 500) } }
        })
        val h = buildMap { put("User-Agent", WebSettings.getDefaultUserAgent(a)); CookieManager.getInstance().getCookie(u)?.let { put("Cookie", it) } }
        fun ui(f: () -> Unit) = a.runOnUiThread { if (!cancelled && !a.isDestroyed) f() }
        thread {
            try {
                val site = listOf("youtu", "instagram.", "facebook.", "fb.watch").any { it in (android.net.Uri.parse(u).host ?: "") }
                if (!site) {
                    val c = Engine.open(u, h, "bytes=0-0")
                    val type = (c.contentType ?: "").lowercase(); val code = c.responseCode
                    val name = URLUtil.guessFileName(c.url.toString(), c.getHeaderField("Content-Disposition"), type.substringBefore(';'))
                    c.disconnect()
                    if (code in 200..299 && listOf("text/html", "mpegurl", "dash+xml").none { it in type }) {
                        ui { wait.dismiss(); choose(a, Info(name.substringBeforeLast('.'), listOf(Q("File: $name", u, null, name.substringAfterLast('.'), h)), "", "").also { it.page = u }) }
                        return@thread
                    }
                }
                ui { msg.text = "Video ki qualities nikal rahe hain…\nPehli baar thoda time lagta hai" }
                val start = System.currentTimeMillis()
                val res = load(a.applicationContext, u).get()
                ui { res.page = u; wait.dismiss(); choose(a, res) }
            } catch (e: Exception) {
                Log.e("FastDL", u, e)
                val why = (e.cause ?: e).message?.substringAfter("ERROR:")?.take(600) ?: e.toString()
                ui {
                    wait.dismiss()
                    AlertDialog.Builder(a).setTitle("Fetch nahi hua").setMessage(why)
                        .setPositiveButton("Error copy karo") { _, _ -> a.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("error", why)) }
                        .setNeutralButton("Browser me kholo") { _, _ -> a.startActivity(Intent(a, BrowserActivity::class.java).putExtra("u", u)) }.show()
                }
            }
        }
    }

    private fun parse(j: JSONObject): Info {
        val title = j.optString("title", "video").replace(Regex("[\\\\/:*?\"<>|\\n]"), "_").take(80)
        fun JSONObject.s(k: String) = if (isNull(k)) "" else optString(k)
        fun JSONObject.h() = optJSONObject("http_headers")?.let { o -> o.keys().asSequence().associateWith { o.getString(it) } } ?: emptyMap()
        fun JSONObject.bytes() = optLong("filesize", optLong("filesize_approx"))
        fun mb(n: Long) = if (n > 0) "  •  %.1f MB".format(n / 1048576.0) else ""
        val a = j.optJSONArray("formats")
        val all = if (a == null) listOf(j) else (0 until a.length()).map { a.getJSONObject(it) }
        val ok = all.filter { it.s("url").startsWith("http") && it.s("protocol") in listOf("", "http", "https") && it.s("ext") != "mhtml" }
        val audios = ok.filter { it.s("vcodec") == "none" && it.s("acodec") != "none" }.sortedWith(compareByDescending<JSONObject> { it.optInt("language_preference") }.thenByDescending { it.optDouble("abr", 0.0) })
        val out = mutableListOf<Q>()
        val seen = mutableSetOf<Int>()
        ok.filter { it.s("vcodec") != "none" }.sortedByDescending { it.optInt("height") * 10 + if (it.s("acodec") != "none") 1 else 0 }.forEach { f ->
            val height = f.optInt("height"); val ext = f.s("ext"); val v = f.s("vcodec")
            var audio: String? = null
            var extra = 0L
            if (f.s("acodec") == "none") {
                if (!(ext == "mp4" && v.startsWith("avc")) && !(ext == "webm" && v.startsWith("vp"))) return@forEach
                val track = audios.firstOrNull { it.s("ext") == if (ext == "mp4") "m4a" else "webm" } ?: return@forEach
                audio = track.s("url"); extra = track.bytes()
            }
            if (seen.add(height)) out += Q("🎬  ${if (height > 0) "${height}p" else "Video"}  $ext${mb(if (f.bytes() > 0) f.bytes() + extra else 0)}", f.s("url"), audio, ext, f.h(), tracks = if (audio == null) emptyList() else audios.filter { it.s("ext") == (if (ext == "mp4") "m4a" else "webm") && it.s("language").isNotEmpty() }.distinctBy { it.s("language") }.take(9).map { it.s("language") to it.s("url") })
        }
        all.firstOrNull { it.s("protocol").startsWith("m3u8") && it.s("manifest_url").isNotEmpty() }
            ?.let { out += Q("🎬  Stream (saari quality)", it.s("manifest_url"), null, "m3u8", it.h()) }
        audios.distinctBy { it.s("ext") }.forEach { out += Q("🎵  Audio ${it.s("ext")}${mb(it.bytes())}", it.s("url"), null, it.s("ext"), it.h()) }
        return Info(title, out, j.s("thumbnail"), j.s("duration_string"))
    }

    private fun pickAudio(a: Activity, title: String, q: Q) {
        val on = BooleanArray(q.tracks.size) { it == 0 }
        AlertDialog.Builder(a).setTitle("Video me kaunse audio rakhne hain?")
            .setMultiChoiceItems(q.tracks.map { it.first }.toTypedArray(), on) { _, i, x -> on[i] = x }
            .setPositiveButton("Download") { _, _ ->
                val pick = q.tracks.filterIndexed { i, _ -> on[i] }.ifEmpty { q.tracks.take(1) }
                Engine.download(a, "$title.mp4", q.url, q.h, pick.joinToString("\n") { "${it.first}\t${it.second}" })
            }.show()
    }

    fun choose(a: Activity, info: Info) {
        val sheet = Dialog(a, android.R.style.Theme_Material_NoActionBar)
        val page = a.column()
        if (info.thumb.isNotEmpty()) {
            val img = ImageView(a).apply { adjustViewBounds = true; background = a.box("#FFFDF7"); clipToOutline = true }
            page.addView(img, LinearLayout.LayoutParams(-1, a.dp(190)))
            thread { runCatching { android.graphics.BitmapFactory.decodeStream(Engine.open(info.thumb, emptyMap()).inputStream) }.getOrNull()?.let { b -> a.runOnUiThread { img.setImageBitmap(b) } } }
        }
        page.addView(a.text(info.title, 18f, true), a.gap())
        if (info.length.isNotEmpty()) page.addView(a.text("Length: ${info.length}", 13f))
        if ("backup" in info.note) page.addView(a.text("${info.note}\n(copy karne ke liye tap karo)", 11f).apply {
            setOnClickListener { a.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("note", info.note)) }
        })
        var section = ""
        val unknown = mutableListOf<Pair<Q, TextView>>()
        fun size(n: Long) = "%.1f MB".format(n / 1048576.0)
        fun clen(u: String?) = u?.let { Regex("[?&]clen=(\\d+)").find(it)?.groupValues?.get(1)?.toLong() }
        info.list.forEachIndexed { i, q ->
            val audio = q.label.startsWith("🎵")
            val kind = if (audio) "Audio" else "Video"
            if (kind != section) { section = kind; page.addView(a.text(kind, 17f, true), a.gap()) }
            val name = q.label.substringAfter("  ").substringBefore("  •")
            val height = Regex("(\\d+)p").find(name)?.groupValues?.get(1)?.toInt()
            val color = when { audio -> "#15803D"; height == null -> "#475569"; height >= 1080 -> "#C2410C"; height >= 720 -> "#6D28D9"; else -> "#0F766E" }
            val known = q.label.substringAfter("•  ", "").ifEmpty {
                val v = clen(q.url)
                if (v != null && (q.audio == null || clen(q.audio) != null)) size(v + (clen(q.audio) ?: 0)) else ""
            }
            val detail = a.text(known.ifEmpty { if (q.ext == "m3u8") "Stream" else "Size nikal rahe hain…" }, 13f)
            if (known.isEmpty() && q.ext != "m3u8") unknown.add(q to detail)
            val row = LinearLayout(a).apply {
                background = a.box("#FFFDF7"); gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(a.dp(10), a.dp(10), a.dp(8), a.dp(10))
                addView(a.text(if (audio) "♪" else height?.let { "${it}p" } ?: "▶", 13f, true).apply {
                    gravity = android.view.Gravity.CENTER
                    background = GradientDrawable().apply { setColor(Color.parseColor(color)); cornerRadius = a.dp(14).toFloat() }
                }, LinearLayout.LayoutParams(a.dp(58), a.dp(48)))
                addView(LinearLayout(a).apply {
                    orientation = LinearLayout.VERTICAL; setPadding(a.dp(12), 0, a.dp(4), 0)
                    addView(a.text(q.ext.uppercase() + if (audio) " audio" else "", 15f, true)); addView(detail)
                }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(a.pill("Play", "#FFFDF7") { if (Party.active && !Party.owner) Toast.makeText(a, "Room me video sirf owner badal sakta hai", Toast.LENGTH_SHORT).show()
                    else { PlayerActivity.list = info.list; PlayerActivity.page = info.page.ifEmpty { q.url }; a.startActivity(Intent(a, PlayerActivity::class.java).putExtra("i", i)) } })
                if (q.save) addView(a.pill("Get", "#FFD6A5") { sheet.dismiss(); if (q.ext == "m3u8") Hls.pick(a, info.title, q) else if (q.tracks.size > 1 && q.ext == "mp4" && android.os.Build.VERSION.SDK_INT >= 26) pickAudio(a, info.title, q) else Engine.download(a, "${info.title}.${q.ext}", q.url, q.h, q.audio) },
                    LinearLayout.LayoutParams(-2, -2).apply { marginStart = a.dp(6) })
            }
            page.addView(row, a.gap()); row.rise(i)
        }
        if (unknown.isNotEmpty()) thread {
            fun total(u: String, h: Map<String, String>) = Engine.open(u, h, "bytes=0-0").let { c ->
                (c.getHeaderField("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: -1L).also { c.disconnect() }
            }
            unknown.forEach { (q, view) ->
                val text = runCatching {
                    val v = total(q.url, q.h); val s = q.audio?.let { total(it, q.h) } ?: 0L
                    if (v > 0 && s >= 0) size(v + s) else "Size pata nahi"
                }.getOrDefault("Size pata nahi")
                a.runOnUiThread { view.text = text }
            }
        }
        sheet.setContentView(ScrollView(a).apply { addView(page); setBackgroundColor(PAPER); fitsSystemWindows = true })
        sheet.show()
    }
}
