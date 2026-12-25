package app.dl
import android.app.*
import android.content.*
import android.net.Uri
import android.os.*
import android.view.*
import android.view.inputmethod.EditorInfo
import android.webkit.*
import android.widget.*
import java.io.ByteArrayInputStream
import kotlin.concurrent.thread

fun Context.pill(t: String, color: String, go: () -> Unit) = text(t, 16f, true).apply {
    gravity = Gravity.CENTER; background = box(color);     setPadding(dp(14), dp(10), dp(14), dp(10)); isClickable = true
    foreground = obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground)).run { getDrawable(0).also { recycle() } }
    setOnClickListener { go() }
}
fun Context.cell(weight: Float = 1f) = LinearLayout.LayoutParams(0, -2, weight).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) }

class Tab(val web: WebView) {
    var page = ""
    val found = java.util.concurrent.CopyOnWriteArrayList<Q>()
}

class BrowserActivity : Activity() {
    private val tabs = mutableListOf<Tab>()
    private lateinit var cur: Tab
    private lateinit var bar: EditText
    private lateinit var load: ProgressBar
    private lateinit var holder: FrameLayout
    private lateinit var label: TextView
    private lateinit var count: TextView
    private lateinit var guard: TextView
    @Volatile private var shield = true
    @Volatile private var blocked = 0
    private var full: View? = null
    private var done: WebChromeClient.CustomViewCallback? = null
    private val later = Handler(Looper.getMainLooper())

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        if (ads.isEmpty()) thread { runCatching { ads = assets.open("hosts").bufferedReader().useLines { l -> l.filter { it.startsWith("0.0.0.0 ") }.map { it.substring(8).substringBefore(' ') }.toHashSet() } } }
        bar = input("Search ya website")
        bar.imeOptions = EditorInfo.IME_ACTION_GO
        bar.setOnEditorActionListener { _, _, _ ->
            val t = bar.text.toString().trim()
            cur.web.loadUrl(if (t.startsWith("http")) t else if ('.' in t && ' ' !in t) "https://$t" else "https://www.google.com/search?q=" + Uri.encode(t))
            getSystemService(android.view.inputmethod.InputMethodManager::class.java).hideSoftInputFromWindow(bar.windowToken, 0)
            true
        }
        load = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        holder = FrameLayout(this)
        count = pill("1", "#FFFDF7") { showTabs() }
        label = pill("Download", "#FFD6A5") { grab() }
        guard = pill("🛡 0", "#FFFDF7") {
            shield = !shield; guard.text = if (shield) "🛡 $blocked" else "🛡 Off"
            Toast.makeText(this, if (shield) "Ad block on" else "Ad block off: asli website", Toast.LENGTH_SHORT).show()
            cur.web.reload()
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; fitsSystemWindows = true; setBackgroundColor(PAPER); setPadding(dp(6), 0, dp(6), 0)
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(pill("✕", "#FFADAD") { finish() })
                addView(bar, cell())
                addView(count)
            })
            addView(load, LinearLayout.LayoutParams(-1, dp(4)))
            addView(holder, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(label, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
            addView(LinearLayout(context).apply {
                addView(pill("‹", "#FFFDF7") { if (cur.web.canGoBack()) cur.web.goBack() }, cell())
                addView(pill("›", "#FFFDF7") { if (cur.web.canGoForward()) cur.web.goForward() }, cell())
                addView(pill("⌂", "#FFFDF7") { cur.web.loadUrl(HOME) }, cell())
                addView(guard, cell(1.4f))
                addView(pill("↻", "#FFFDF7") { cur.web.reload() }, cell())
                addView(pill("↓", "#FFFDF7") { startActivity(Intent(context, DownloadsActivity::class.java)) }, cell())
            })
        })
        newTab(intent.getStringExtra("u") ?: HOME)
    }

    private fun newTab(url: String) {
        if (tabs.size >= 8) tabs.first { it !== cur }.let { old -> tabs.remove(old); old.web.destroy() }
        val web = WebView(this)
        val tab = Tab(web)
        web.settings.javaScriptEnabled = true; web.settings.domStorageEnabled = true
        web.settings.setSupportMultipleWindows(true)
        web.settings.userAgentString = web.settings.userAgentString.replace("; wv", "").replace("Version/4.0 ", "")
        web.settings.useWideViewPort = true; web.settings.loadWithOverviewMode = true
        web.settings.builtInZoomControls = true; web.settings.displayZoomControls = false
        web.settings.databaseEnabled = true
        web.settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.setOnLongClickListener {
            val hit = web.hitTestResult
            val link = hit.extra
            if (hit.type == WebView.HitTestResult.SRC_ANCHOR_TYPE && link != null) {
                AlertDialog.Builder(this).setItems(arrayOf("Naye tab me kholo", "Link copy karo")) { _, i -> if (i == 0) newTab(link) else copy(link) }.show()
                true
            } else false
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? {
                if (shield && !r.isForMainFrame && isAd(r.url.host)) { blocked++; return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0))) }
                sniff(tab, r)
                return null
            }
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                if (r.url.scheme?.startsWith("http") != true) return true
                return shield && r.isForMainFrame && !r.hasGesture() && isAd(r.url.host)
            }
            override fun onPageFinished(v: WebView, u: String) { if (shield) v.evaluateJavascript(CLEAN, null) }
            override fun onRenderProcessGone(v: WebView, d: RenderProcessGoneDetail): Boolean {
                later.post { if (tab in tabs) { close(tab); if (tabs.isEmpty()) finish() } }
                return true
            }
            override fun doUpdateVisitedHistory(v: WebView, u: String, reload: Boolean) {
                if (u != tab.page) { tab.page = u; tab.found.clear(); if (tab === cur) refresh() }
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(v: WebView, p: Int) { if (tab === cur) progress(p) }
            override fun onShowCustomView(view: View, cb: CustomViewCallback) {
                full = view; done = cb; view.setBackgroundColor(android.graphics.Color.BLACK)
                (window.decorView as FrameLayout).addView(view, FrameLayout.LayoutParams(-1, -1))
            }
            override fun onHideCustomView() = exitFull()
            override fun onCreateWindow(v: WebView, dialog: Boolean, gesture: Boolean, msg: Message): Boolean {
                if (!gesture) return false
                val type = v.hitTestResult.type
                val tapped = type == WebView.HitTestResult.SRC_ANCHOR_TYPE || type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
                val probe = WebView(v.context)
                probe.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(w: WebView, r: WebResourceRequest): Boolean {
                        val ok = !shield || (!isAd(r.url.host) && (tapped || site(r.url.host) == site(Uri.parse(tab.page).host)
                            || r.url.host.orEmpty().let { it.startsWith("accounts.") || it.startsWith("login.") }))
                        if (ok) newTab(r.url.toString()) else { blocked++; Toast.makeText(this@BrowserActivity, "Popup block kiya", Toast.LENGTH_SHORT).show() }
                        later.post { probe.destroy() }
                        return true
                    }
                }
                (msg.obj as WebView.WebViewTransport).webView = probe; msg.sendToTarget()
                return true
            }
        }
        web.setDownloadListener { u, ua, cd, mime, _ ->
            if (!u.startsWith("http")) return@setDownloadListener
            val name = URLUtil.guessFileName(u, cd, mime)
            val h = buildMap { put("User-Agent", ua); CookieManager.getInstance().getCookie(u)?.let { put("Cookie", it) } }
            AlertDialog.Builder(this).setTitle(name).setPositiveButton("Download") { _, _ -> Engine.download(this, name, u, h) }
                .setNeutralButton("Play") { _, _ -> streamLink(u, h) }.setNegativeButton("Cancel", null).show()
        }
        tabs.add(tab); show(tab); web.loadUrl(url)
    }

    private fun site(h: String?) = h.orEmpty().split('.').takeLast(2).joinToString(".")
    private fun isAd(h: String?): Boolean {
        var host = h ?: return false
        while ('.' in host) { if (host in ads || host in POPUPS) return true; host = host.substringAfter('.') }
        return false
    }

    private fun progress(p: Int) { if (shield) guard.text = "🛡 $blocked"; load.progress = p; load.visibility = if (p < 100) View.VISIBLE else View.INVISIBLE }

    private fun show(t: Tab) {
        tabs.forEach { if (it !== t) it.web.onPause() }
        cur = t; t.web.onResume(); holder.removeAllViews(); holder.addView(t.web)
        count.text = "${tabs.size}"; progress(t.web.progress); refresh()
    }

    private fun close(t: Tab) {
        val i = tabs.indexOf(t); tabs.remove(t); holder.removeView(t.web); t.web.destroy()
        if (tabs.isEmpty()) finish() else show(if (t === cur) tabs[i.coerceAtMost(tabs.size - 1)] else cur)
    }

    private fun showTabs() {
        val list = column()
        val d = Dialog(this, android.R.style.Theme_Material_NoActionBar)
        list.addView(pill("＋ Naya tab", "#CAFFBF") { d.dismiss(); newTab(HOME) })
        tabs.toList().forEach { t ->
            list.addView(LinearLayout(this).apply {
                addView(pill((t.web.title?.ifEmpty { null } ?: "Naya tab").take(40), if (t === cur) "#BDE0FE" else "#FFFDF7") { d.dismiss(); show(t) }, cell())
                addView(pill("✕", "#FFADAD") { d.dismiss(); close(t); if (tabs.isNotEmpty()) showTabs() })
            }, gap())
        }
        d.setContentView(ScrollView(this).apply { addView(list); setBackgroundColor(PAPER); fitsSystemWindows = true })
        d.show()
    }

    private fun refresh() {
        val t = cur; val u = t.page
        bar.setText(u); later.removeCallbacksAndMessages(null)
        label.text = if (t.found.isEmpty()) "Download" else "Download  ·  ${t.found.size} media"
        if (!Fetch.isVideo(u)) return
        label.text = "Qualities aa rahi hain…"
        later.postDelayed({
            val job = Fetch.load(applicationContext, u)
            thread {
                val ok = runCatching { job.get() }.isSuccess
                runOnUiThread { if (!isDestroyed && cur === t && t.page == u) label.text = if (ok) "Download ready" else "Fetch fail, details dekho" }
            }
        }, 800)
    }

    private fun sniff(t: Tab, r: WebResourceRequest) {
        val ext = r.url.path?.substringAfterLast('.', "")?.lowercase() ?: return
        if (ext !in listOf("mp4", "webm", "m4a", "mp3", "m3u8", "mpd") || r.url.scheme?.startsWith("http") != true) return
        val u = r.url.toString().replace(Regex("&(bytestart|byteend)=\\d+"), "")
        if (t.found.size >= 30 || t.found.any { it.url == u }) return
        val h = HashMap(r.requestHeaders).apply { remove("Range"); CookieManager.getInstance().getCookie(u)?.let { put("Cookie", it) } }
        t.found.add(Q(if (ext == "m3u8") "🎬  Main video stream ${t.found.size + 1}" else "${if (ext == "m4a" || ext == "mp3") "🎵" else "🎬"}  Media ${t.found.size + 1}  $ext", u, null, ext, h, ext != "mpd"))
        runOnUiThread { if (!isDestroyed && t === cur && !Fetch.isVideo(t.page)) label.text = "Download  ·  ${t.found.size} media" }
    }

    private fun grab() {
        val u = cur.web.url ?: return
        if (cur.found.isEmpty() || "youtu" in u || Fetch.ready(u) != null) Fetch.run(this, u)
        else Fetch.choose(this, Info((cur.web.title ?: "video").replace(Regex("[\\\\/:*?\"<>|\\n]"), "_").take(80), cur.found.sortedByDescending { it.ext == "m3u8" }, "", ""))
    }

    private fun exitFull() {
        full?.let { (window.decorView as FrameLayout).removeView(it) }
        full = null; done?.onCustomViewHidden(); done = null
    }
    @Deprecated("") override fun onBackPressed() {
        if (full != null) exitFull() else if (cur.web.canGoBack()) cur.web.goBack() else if (tabs.size > 1) close(cur) else super.onBackPressed()
    }
    override fun onDestroy() { later.removeCallbacksAndMessages(null); tabs.forEach { it.web.destroy() }; super.onDestroy() }

    companion object {
        private const val HOME = "https://www.google.com"
        private val POPUPS = setOf("popads.net", "popcash.net", "propellerads.com", "adsterra.com", "exoclick.com", "onclickalgo.com", "doubleclick.net", "googlesyndication.com", "highperformanceformat.com", "juicyads.com", "trafficjunky.net", "hilltopads.net", "clickadu.com", "monetag.com")
        private const val CLEAN = "if(!window.__fdl){window.__fdl=1;var s=document.createElement('style');s.textContent='ins.adsbygoogle,[id^=google_ads],[id^=div-gpt-ad],iframe[src*=doubleclick],ytm-promoted-sparkles-web-renderer,ytm-companion-slot,ytd-ad-slot-renderer,ytm-promoted-video-renderer{display:none!important}';document.documentElement.appendChild(s);setInterval(function(){if(!/youtube/.test(location.host))return;var b=document.querySelector('.ytp-ad-skip-button,.ytp-ad-skip-button-modern,.ytp-skip-ad-button');if(b)b.click();var v=document.querySelector('.ad-showing video');if(v&&isFinite(v.duration))v.currentTime=v.duration},500)}"
        @Volatile private var ads = emptySet<String>()
    }
}

