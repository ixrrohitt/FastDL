package app.dl
import android.app.*
import android.content.*
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.*
import android.view.*
import android.widget.*

/** Progress ring that glides to its value; it redraws only while something is moving. */
class Ring(c: Context) : View(c) {
    var target = 0f; var spin = false; var running = false
    private var shown = 0f
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; textAlign = Paint.Align.CENTER; typeface = c.face(true) }
    override fun onDraw(cv: Canvas) {
        val w = width * .09f
        val box = RectF(w, w, width - w, height - w)
        p.style = Paint.Style.STROKE; p.strokeWidth = w; p.color = Color.parseColor("#262B3D")
        cv.drawOval(box, p)
        p.color = Color.parseColor(if (running) "#7C6CFF" else "#F5A524")
        shown += (target - shown) * .2f
        if (spin) cv.drawArc(box, (SystemClock.uptimeMillis() / 3 % 360).toFloat(), 90f, false, p) else cv.drawArc(box, -90f, 360 * shown, false, p)
        p.style = Paint.Style.FILL; p.textSize = width * .22f; p.color = Color.WHITE
        cv.drawText(if (spin) "•••" else "${(shown * 100).toInt()}%", width / 2f, height / 2f + p.textSize * .35f, p)
        if (running || spin || Math.abs(target - shown) > .004f) postInvalidateDelayed(32)
    }
}

/** One running job: ring, name, live details, pause/resume and cancel. */
class JobCard(a: Activity, name: String, toggle: () -> Unit, cancel: () -> Unit) {
    val ring = Ring(a)
    val info = a.text("", 12f).apply { alpha = .7f }
    private val main = a.pill("Pause", "#FFD6A5") { toggle() }
    val view = a.column().apply {
        background = a.box("#FFFDF7")
        addView(LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(ring, LinearLayout.LayoutParams(a.dp(64), a.dp(64)))
            addView(a.column().apply { setPadding(a.dp(14), 0, 0, 0); addView(a.text(name, 15f, true).apply { maxLines = 2 }); addView(info) }, LinearLayout.LayoutParams(0, -2, 1f))
        })
        addView(LinearLayout(a).apply {
            addView(main, a.cell())
            addView(a.pill("Cancel", "#FFFDF7") { AlertDialog.Builder(a).setTitle("Download cancel karein?").setMessage(name).setPositiveButton("Haan, cancel") { _, _ -> cancel() }.setNegativeButton("Nahi", null).show() }, a.cell())
        }, a.gap())
    }
    fun update(progress: Float, running: Boolean, unknown: Boolean, details: String) {
        ring.target = progress.coerceIn(0f, 1f); ring.running = running; ring.spin = unknown && running; ring.invalidate()
        info.text = details; main.text = if (running) "Pause" else "Resume"
    }
}

fun Activity.musicCard(): JobCard {
    val card = JobCard(this, Music.title, { Music.togglePause() }) { Music.stop() }
    return card
}
fun JobCard.showMusic() {
    val t = Music.current
    val part = if (t != null && t.total > 0) t.done.get().toFloat() / t.total else 0f
    update(if (Music.total > 0) (Music.index + part) / Music.total else 0f, !Music.paused, false,
        (if (Music.paused) "Paused  ·  " else "") + "${minOf(Music.index + 1, Music.total)}/${Music.total}  ·  ${Music.status}")
}

class DownloadsActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private var key: Any? = null

    override fun onResume() {
        super.onResume(); key = null
        val rows = mutableListOf<() -> Unit>()
        main.post(object : Runnable {
            override fun run() {
                val active = Engine.tasks.filter { it.state != "Complete" }
                val history = prefs().getString("list", "")!!
                val now = listOf(active, Music.busy, history)
                if (now != key) { val first = key == null; key = now; build(active, history, rows, first) }
                rows.forEach { it() }
                main.postDelayed(this, 500)
            }
        })
    }
    override fun onPause() { main.removeCallbacksAndMessages(null); super.onPause() }
    private fun prefs() = getSharedPreferences("history", MODE_PRIVATE)

    private fun build(active: List<Task>, history: String, rows: MutableList<() -> Unit>, first: Boolean) {
        rows.clear()
        val page = column()
        val files = history.lines().map { it.split('\t') }.filter { it.size == 3 }
        val count = active.size + if (Music.busy) 1 else 0
        page.addView(column().apply { background = box("HERO"); addView(text("Downloads", 28f, true)); addView(text("$count chal rahe  ·  ${files.size} complete", 13f)) })
        if (Music.busy) musicCard().let { c -> page.addView(c.view, gap()); rows.add { c.showMusic() } }
        active.forEach { t ->
            val card = JobCard(this, t.name, { if (t.running) t.stop = true else Engine.run(applicationContext, t) }) {
                t.cancelled = true; t.stop = true
                if (!t.running) Engine.tmp(applicationContext, t).forEach { it.deleteRecursively() }
                Engine.tasks.remove(t); Engine.store(applicationContext)
            }
            page.addView(card.view, gap())
            var last = t.done.get()
            rows.add {
                val done = t.done.get()
                val speed = (done - last).coerceAtLeast(0) * 2; last = done
                val left = if (speed > 0 && t.total > done) "  ·  ${(t.total - done) / speed}s" else ""
                card.update(if (t.total > 0) done.toFloat() / t.total else 0f, t.running, t.total <= 0 || t.state == "Merging",
                    if (t.state == "Downloading") "%.1f / %.1f MB  ·  %.1f MB/s".format(done / 1048576.0, t.total.coerceAtLeast(0) / 1048576.0, speed / 1048576.0) + left else t.state)
            }
        }
        if (count == 0 && files.isEmpty()) page.addView(text("Abhi yahan kuch nahi hai.\nKoi link fetch karke download karo.", 15f).apply { gravity = Gravity.CENTER; alpha = .6f; setPadding(0, dp(60), 0, 0) })
        if (files.isNotEmpty()) page.addView(text("COMPLETE", 13f, true).apply { alpha = .6f }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(22) })
        files.forEach { (name, uri, mime) -> page.addView(fileRow(name, uri, mime), gap()) }
        if (first) for (i in 0 until page.childCount) page.getChildAt(i).rise(i)
        setContentView(ScrollView(this).apply { addView(page); setBackgroundColor(PAPER); fitsSystemWindows = true })
    }

    private fun fileRow(name: String, uri: String, mime: String) = LinearLayout(this).apply {
        background = box("#FFFDF7"); gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), dp(10), dp(6), dp(10))
        val (tag, color) = when { mime.startsWith("video") -> "▶" to "#6D28D9"; mime.startsWith("audio") -> "♪" to "#15803D"; "zip" in mime -> "ZIP" to "#C2410C"; "package" in mime -> "APK" to "#0F766E"; else -> "FILE" to "#475569" }
        addView(text(tag, 13f, true).apply { gravity = Gravity.CENTER; background = GradientDrawable().apply { setColor(Color.parseColor(color)); cornerRadius = dp(14).toFloat() } }, LinearLayout.LayoutParams(dp(48), dp(48)))
        addView(text(name, 14f, true).apply { maxLines = 2; setPadding(dp(12), 0, dp(4), 0) }, LinearLayout.LayoutParams(0, -2, 1f))
        addView(text("⋮", 24f).apply { setPadding(dp(14), dp(6), dp(14), dp(6)); setOnClickListener { menu(name, uri, mime) } })
        setOnClickListener { open(uri, mime) }
    }

    private fun open(uri: String, mime: String) {
        if (mime.startsWith("video") || mime.startsWith("audio")) {
            if (Party.active && !Party.owner) Party.leave()
            PlayerActivity.list = listOf(Q("File", uri, null, "mp4", emptyMap(), false)); PlayerActivity.page = uri
            startActivity(Intent(this, PlayerActivity::class.java))
        } else runCatching { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(uri), mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
            .onFailure { Toast.makeText(this, "Downloads folder me hai, ise kholne wali app nahi mili", Toast.LENGTH_LONG).show() }
    }

    private fun menu(name: String, uri: String, mime: String) {
        AlertDialog.Builder(this).setTitle(name).setItems(arrayOf("Kholo", "Share karo", "File delete karo", "Sirf list se hatao")) { _, i ->
            if (i == 0) open(uri, mime)
            else if (i == 1) startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, Uri.parse(uri)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share"))
            else {
                if (i == 2) runCatching { contentResolver.delete(Uri.parse(uri), null, null) }
                prefs().edit().putString("list", prefs().getString("list", "")!!.lines().filter { it != "$name\t$uri\t$mime" }.joinToString("\n")).apply()
            }
        }.show()
    }
}
