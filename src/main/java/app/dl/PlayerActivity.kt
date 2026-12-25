package app.dl
import android.app.*
import android.content.*
import android.os.*
import android.widget.*
import androidx.media3.common.*
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.*
import androidx.media3.ui.PlayerView
import androidx.media3.ui.AspectRatioFrameLayout
import android.content.pm.ActivityInfo
import org.json.JSONObject

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlayerActivity : Activity() {
    companion object { var list = listOf<Q>(); var page = "" }
    private lateinit var p: ExoPlayer
    private var index = 0
    private var audio: String? = null
    private var applying = false
    private var retries = 0
    private var started = false
    private var calmUntil = 0L
    private val stalls = mutableListOf<Long>()
    private var refreshed = 0
    private var warned = -1
    private var quietUntil = 0L
    private var loading = ""
    private val beat = Handler(Looper.getMainLooper())

    private fun source(q: Q): MediaSource {
        val http = DefaultHttpDataSource.Factory().setDefaultRequestProperties(q.h).setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000).setReadTimeoutMs(20_000)
        val f = DefaultMediaSourceFactory(androidx.media3.datasource.DefaultDataSource.Factory(this, androidx.media3.datasource.DataSource.Factory { Chunked(http.createDataSource()) }),
            androidx.media3.extractor.DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true))
        val type = when (q.ext) { "m3u8" -> MimeTypes.APPLICATION_M3U8; "mpd" -> MimeTypes.APPLICATION_MPD; else -> null }
        val v = f.createMediaSource(MediaItem.Builder().setUri(q.url).setMimeType(type).build())
        val a = if (q.audio == null) null else audio ?: q.audio.substringBefore('\n').substringAfter('\t')
        return if (a == null) v else MergingMediaSource(v, f.createMediaSource(MediaItem.fromUri(a)))
    }
    private fun play(i: Int, at: Long) { applying = true; retries = 0; index = i; started = false; stalls.clear(); p.setMediaSource(source(list[i]), at); p.prepare(); p.play(); applying = false }
    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    private fun publish(seek: Boolean = false) {
        if (!Party.owner) return
        val j = JSONObject().put("page", if (page.startsWith("content:")) Share.serve(this, page) else page).put("pos", p.currentPosition).put("play", p.playWhenReady)
        val q = list.getOrNull(index)
        if (q != null && q.audio == null && page.startsWith("http") && listOf("youtu", "instagram.", "facebook.").none { it in page })
            j.put("media", q.url).put("ext", q.ext).put("ua", q.h["User-Agent"].orEmpty()).put("ref", q.h["Referer"].orEmpty())
        Party.send(j.put("seek", seek))
    }
    private fun command(seek: Boolean = false) {
        if (applying || !Party.active) return
        if (Party.owner) return publish(seek)
        quietUntil = SystemClock.elapsedRealtime() + 3000
        Party.send(JSONObject().put("pos", p.currentPosition).put("play", p.playWhenReady).put("seek", seek))
    }

    private fun receive(j: JSONObject) {
        val link = j.optString("page")
        val who = j.optString("by", "Dost")
        if (Party.owner && j.optBoolean("hello")) { toast("$who room me aa gaya"); return publish() }
        if (Party.owner && p.playWhenReady != j.optBoolean("play")) toast("$who ne ${if (j.optBoolean("play")) "play" else "pause"} kiya")
        if (!Party.owner && link.isNotEmpty() && link != page) return open(link)
        if (!Party.owner && j.optBoolean("closed")) { toast("Host ne video band kar di"); return finish() }
        val jump = j.optBoolean("seek")
        if (list.isEmpty() || (!Party.owner && !jump && SystemClock.elapsedRealtime() < quietUntil)) return
        applying = true
        val drift = j.optLong("pos") - p.currentPosition
        val far = Math.abs(drift)
        val buffering = p.playbackState == Player.STATE_BUFFERING
        if ((jump && far > 1500) || (!Party.owner && far > 8000 && !buffering)) p.seekTo(j.optLong("pos") + if (j.optBoolean("play")) 700 else 0)
        // small gaps are closed by playing slightly faster or slower, which never empties the buffer
        else if (!Party.owner && !buffering) p.setPlaybackSpeed(if (drift > 1200) 1.08f else if (drift < -1200) 0.93f else 1f)
        p.playWhenReady = j.optBoolean("play")
        applying = false
        if (Party.owner) publish(jump)
    }

    /** YouTube refused the stream link: get a fresh one and carry on from the same second. */
    private fun refresh() {
        val at = p.currentPosition
        val old = list.getOrNull(index)
        val link = page
        toast("Naya link le rahe hain…")
        Thread {
            val info = runCatching { Tube.info(link) }.getOrNull()
            runOnUiThread {
                if (isDestroyed || link != page) return@runOnUiThread
                if (info == null) return@runOnUiThread toast("Naya link nahi mila")
                val i = info.list.indexOfFirst { it.label == old?.label }.coerceAtLeast(0)
                audio = null
                if (list.size == 1) { list = listOf(info.list[i]); play(0, at) } else { list = info.list; play(i, at) }
            }
        }.start()
    }

    private fun lowerQuality() {
        fun height(q: Q) = Regex("(\\d+)p").find(q.label)?.groupValues?.get(1)?.toInt()
        val now = list.getOrNull(index)?.let { height(it) } ?: return
        val next = list.indices.filter { (height(list[it]) ?: 9999) < now }.maxByOrNull { height(list[it])!! } ?: return
        stalls.clear(); toast("Net dheema hai, ${height(list[next])}p par ja rahe hain")
        val at = p.currentPosition
        beat.post { play(next, at) }
    }

    private fun open(link: String) {
        if (loading == link) return
        loading = link; toast("Room ka video load ho raha hai…")
        val host = Party.last
        val media = host?.optString("media").orEmpty()
        val h = mutableMapOf("User-Agent" to host?.optString("ua").orEmpty().ifEmpty { android.webkit.WebSettings.getDefaultUserAgent(this) })
        host?.optString("ref").orEmpty().let { if (it.isNotEmpty()) h["Referer"] = it }
        Thread {
            val file = if (media.isNotEmpty()) Q("Stream", media, null, host!!.optString("ext"), h, false)
                else if ("/fdl/" in link) Q("File", link, null, "mp4", mapOf("ngrok-skip-browser-warning" to "1"), false)
                else if (listOf("youtu", "instagram.", "facebook.").any { it in link }) null else directQ(link, h)
            val info = file?.let { Info("video", listOf(it), "", "") }
                ?: runCatching { Fetch.load(applicationContext, link).get() }.getOrNull()
                ?: Info("video", listOf(Q("Stream", link, null, "mp4", emptyMap())), "", "")
            runOnUiThread { if (!isDestroyed && loading == link) { list = info.list; page = link; audio = null
                val light = info.list.indexOfFirst { q -> (Regex("(\\d+)p").find(q.label)?.groupValues?.get(1)?.toInt() ?: 9999) <= 480 }
                play(maxOf(light, 0), Party.last?.optLong("pos") ?: 0) } }
        }.start()
    }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        val joining = Party.active && !Party.owner
        if (list.isEmpty() && !joining) return finish()
        p = ExoPlayer.Builder(this).setLoadControl(androidx.media3.exoplayer.DefaultLoadControl.Builder()
            .setBufferDurationsMs(50_000, 180_000, if (Party.active && !Party.owner) 2_500 else 1_000, if (Party.active && !Party.owner) 5_000 else 2_000).setBackBuffer(30_000, true).build()).build()
        p.addListener(object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) { if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) command() }
            override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) { if (reason == Player.DISCONTINUITY_REASON_SEEK) { calmUntil = SystemClock.elapsedRealtime() + 6000; command(true) } }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) started = true
                if (state == Player.STATE_BUFFERING && started && SystemClock.elapsedRealtime() > calmUntil) {
                    val now = SystemClock.elapsedRealtime()
                    stalls.add(now); stalls.removeAll { now - it > 60_000 }
                    if (stalls.size >= 3) lowerQuality()
                }
                if (state == Player.STATE_READY && !p.isCurrentMediaItemSeekable && !p.isCurrentMediaItemLive && warned != index) {
                    warned = index; toast("Is link ka server aage-peeche karne nahi deta. Dusri quality try karo ya download karke dekho")
                }
            }
            override fun onPlayerError(error: PlaybackException) {
                // one silent retry from the same spot, then show the real reason
                val status = generateSequence<Throwable>(error) { it.cause }
                    .filterIsInstance<androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode
                if (status == 403 && "youtu" in page && refreshed++ < 3) return refresh()
                if (retries++ < 1) { p.prepare(); return }
                var cause: Throwable? = error
                val why = StringBuilder(error.errorCodeName)
                while (cause?.cause != null) { cause = cause.cause; why.append("\n").append(cause?.javaClass?.simpleName).append(": ").append(cause?.message?.take(200)) }
                if (!isFinishing) AlertDialog.Builder(this@PlayerActivity).setTitle("Play nahi hua").setMessage(why)
                    .setPositiveButton("Dobara try") { _, _ -> retries = 0; p.prepare() }
                    .setNeutralButton("Error copy") { _, _ -> copy(why.toString()) }.setNegativeButton("Band karo", null).show()
            }
        })
        val view = PlayerView(this).apply {
            player = p; keepScreenOn = true
            setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS); setShowNextButton(false); setShowPreviousButton(false)
        }
        val quality = pill("Quality", "#FFFDF7") {
            AlertDialog.Builder(this).setTitle("Quality").setItems(list.map { it.label.substringAfter("  ") }.toTypedArray()) { _, i -> play(i, p.currentPosition) }.show()
        }
        val language = pill("Audio", "#FFFDF7") {
            val t = list.getOrNull(index)?.tracks.orEmpty()
            if (t.size < 2) toast("Is video me ek hi audio hai")
            else AlertDialog.Builder(this).setTitle("Audio").setItems(t.map { it.first }.toTypedArray()) { _, i -> audio = t[i].second; play(index, p.currentPosition) }.show()
        }
        val fit = pill("Fill", "#FFFDF7") {}
        fit.setOnClickListener {
            val fill = view.resizeMode == AspectRatioFrameLayout.RESIZE_MODE_FIT
            view.resizeMode = if (fill) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
            fit.text = if (fill) "Fit" else "Fill"
        }
        val rotate = pill("Rotate", "#FFFDF7") {
            requestedOrientation = if (resources.configuration.orientation == 2) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        val room = pill("Party", "#FFD6A5") {
            if (!Party.active) {
                Party.name = userName().ifEmpty { "Host" }
                Party.start(newRoomCode(), true) { toast(it) }
            }
            startActivity(Intent(this, RoomActivity::class.java))
        }
        val bar = LinearLayout(this).apply {
            fitsSystemWindows = true; setPadding(dp(8), dp(8), dp(8), dp(8))
            addView(pill("‹", "#FFFDF7") { finish() })
            listOf(quality, language, fit, rotate, room).forEach { addView(it, cell()) }
        }
        view.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { bar.visibility = it })
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(android.graphics.Color.BLACK)
            addView(view, FrameLayout.LayoutParams(-1, -1))
            addView(bar, FrameLayout.LayoutParams(-1, -2))
        })
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = android.view.View.SYSTEM_UI_FLAG_FULLSCREEN or android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        Party.onMessage = { receive(it) }
        if (joining) Party.last?.let { receive(it) } else play(intent.getIntExtra("i", 0), 0)
        beat.post(object : Runnable { override fun run() { publish(); beat.postDelayed(this, 2000) } })
    }
    override fun onStop() { super.onStop(); if (::p.isInitialized) { applying = true; p.pause(); applying = false } }
    override fun onDestroy() {
        if (Party.owner && isFinishing) Party.send(JSONObject().put("page", "").put("closed", true))
        beat.removeCallbacksAndMessages(null); Party.onMessage = null; Share.stop()
        if (::p.isInitialized) p.release()
        super.onDestroy()
    }
}
