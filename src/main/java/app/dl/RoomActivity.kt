package app.dl
import android.app.*
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.os.*
import android.widget.*

class RoomActivity : Activity() {
    companion object { private var opened = "" }
    private val tick = Handler(Looper.getMainLooper())
    private var shown = ""
    private var current: ScrollView? = null

    override fun onResume() {
        super.onResume(); shown = ""
        tick.post(object : Runnable { override fun run() { draw(); tick.postDelayed(this, 700) } })
    }
    override fun onPause() { tick.removeCallbacksAndMessages(null); super.onPause() }

    private fun draw() {
        if (!Party.active) {
            if (Party.error.isEmpty()) return finish()
            if (shown == Party.error) return
            shown = Party.error
            val page = column()
            page.addView(text("Server se connect nahi hua", 20f, true))
            page.addView(text(Party.error, 12f), gap())
            page.addView(pill("Error copy karo", "#FFD6A5") { copy(Party.error) }, gap())
            page.addView(pill("Band karo", "#FFFDF7") { Party.error = ""; finish() }, gap())
            setContentView(ScrollView(this).apply { addView(page); setBackgroundColor(PAPER); fitsSystemWindows = true })
            return
        }
        val state = listOf(Party.code, Party.connected, Party.approved, Party.members, Party.pending, Party.guestControl, Party.autoApprove).toString()
        val link = Party.last?.optString("page").orEmpty()
        val key = Party.code + link
        if (!Party.owner && Party.approved && link.isNotEmpty() && key != opened) {
            opened = key; PlayerActivity.list = emptyList(); PlayerActivity.page = ""
            startActivity(Intent(this, PlayerActivity::class.java))
        }
        if (state == shown) return
        val first = shown.isEmpty()
        shown = state
        val host = Party.owner
        val page = column()

        page.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(pill("‹", "#FFFDF7") { finish() })
            addView(text("Watch party", 20f, true).apply { setPadding(dp(14), 0, 0, 0) }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(text(if (Party.connected) "● Live" else "● Jud rahe hain", 12f, true).apply { setTextColor(Color.parseColor(if (Party.connected) "#3DDC97" else "#F5A524")) })
        })

        page.addView(column().apply {
            background = box("HERO"); gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(18), dp(22), dp(18), dp(16))
            addView(text("ROOM CODE", 11f, true).apply { gravity = Gravity.CENTER; alpha = .7f; letterSpacing = .3f })
            addView(text(if (Party.connected) Party.code else "· · · ·", 36f, true).apply { gravity = Gravity.CENTER; letterSpacing = .18f })
            addView(LinearLayout(context).apply {
                addView(pill("Copy", "#FFFDF7") { if (Party.connected) copy(Party.code) }, cell())
                addView(pill("Invite bhejo", "#FFFDF7") {
                    if (Party.connected) startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, "FastDL watch party join karo. Room code: ${Party.code}"), "Invite"))
                }, cell(1.4f))
            }, gap())
        }, gap())

        fun heading(t: String) = page.addView(text(t, 13f, true).apply { alpha = .6f }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(22) })
        fun person(who: String, role: String, vararg actions: View) = page.addView(LinearLayout(this).apply {
            background = box("#FFFDF7"); gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), dp(10), dp(10), dp(10))
            addView(text(who.take(1).uppercase(), 17f, true).apply {
                gravity = Gravity.CENTER
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.HSVToColor(floatArrayOf((who.hashCode() and 0x7fffffff) % 360f, .55f, .75f))) }
            }, LinearLayout.LayoutParams(dp(42), dp(42)))
            addView(column().apply {
                setPadding(dp(12), 0, dp(4), 0)
                addView(text(who, 15f, true)); addView(text(role, 12f).apply { alpha = .6f })
            }, LinearLayout.LayoutParams(0, -2, 1f))
            actions.forEach { addView(it, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) }) }
        }, gap())

        if (host && Party.pending.isNotEmpty()) {
            heading("JOIN REQUESTS")
            Party.pending.toList().forEach { (id, n) -> person(n, "andar aana chahta hai", pill("✓", "#FFD6A5") { Party.approve(id) }, pill("✕", "#FFFDF7") { Party.remove(id) }) }
        }
        if (!host && !Party.approved) page.addView(column().apply {
            background = box("#FFFDF7"); gravity = Gravity.CENTER_HORIZONTAL
            addView(ProgressBar(context))
            addView(text("Host ki ijazat ka intezaar…", 15f, true).apply { gravity = Gravity.CENTER }, gap())
        }, gap())

        heading("MEMBERS  ·  ${Party.members.size + if (host) 1 else 0}")
        if (host) person(Party.name, "Host  ·  tum")
        Party.members.toList().forEach { (id, n) ->
            if (host) person(n, "Guest", pill("Nikalo", "#FFFDF7") { Party.remove(id) }) else person(n, "Guest")
        }

        fun tile(t: String, icon: Int, color: String, go: () -> Unit) = card(t, "", color, go).apply {
            gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(12), dp(20), dp(12), dp(18))
            addView(ImageView(context).apply { setImageResource(icon) }, 0, LinearLayout.LayoutParams(dp(36), dp(36)).apply { bottomMargin = dp(10) })
            for (i in 1 until childCount) (getChildAt(i) as? TextView)?.gravity = Gravity.CENTER
        }
        fun toggle(t: String, sub: String, on: Boolean, change: (Boolean) -> Unit) = page.addView(LinearLayout(this).apply {
            background = box("#FFFDF7"); gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(12), dp(12), dp(12))
            addView(column().apply { setPadding(0, 0, 0, 0); addView(text(t, 15f, true)); addView(text(sub, 12f).apply { alpha = .6f }) }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(Switch(context).apply { isChecked = on; setOnCheckedChangeListener { _, v -> change(v) } })
        }, gap())

        if (host) {
            heading("KYA DEKHNA HAI")
            page.addView(LinearLayout(this).apply {
                addView(tile("Online link", R.drawable.ic_web, "#BDE0FE") { askLink() }, cell())
                addView(tile("Phone video", R.drawable.ic_video, "#FFD6A5") { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("video/*"), 7) }, cell())
            }, gap())
            heading("ROOM SETTINGS")
            toggle("Guest control", "Dost play, pause aur seek kar sakein", Party.guestControl) { Party.guestControl = it; Party.publish() }
            toggle("Auto approve", "Code wale bina pooche andar aayein", Party.autoApprove) { Party.autoApprove = it }
            page.addView(text("Advanced: apna public link", 13f).apply { gravity = Gravity.CENTER; alpha = .6f; setPadding(0, dp(12), 0, dp(4)); setOnClickListener { askPublic() } }, gap())
        } else if (Party.approved) page.addView(pill("▶  Video dekho", "#FFD6A5") { PlayerActivity.list = emptyList(); PlayerActivity.page = ""; startActivity(Intent(this, PlayerActivity::class.java)) }, gap())

        page.addView(text(if (host) "Room band karo" else "Room chhodo", 15f, true).apply {
            gravity = Gravity.CENTER; setTextColor(Color.parseColor("#FF6B7A")); setPadding(0, dp(14), 0, dp(14))
            background = GradientDrawable().apply { setStroke(dp(1), Color.parseColor("#FF6B7A")); cornerRadius = dp(20).toFloat() }
            setOnClickListener { Party.leave(); Share.stop(); finish() }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(26) })

        if (first) for (i in 0 until page.childCount) page.getChildAt(i).rise(i)
        val scroll = ScrollView(this).apply { addView(page); setBackgroundColor(PAPER); fitsSystemWindows = true }
        // keep the scroll position when the member list changes
        val y = current?.scrollY ?: 0
        current = scroll
        setContentView(scroll)
        scroll.post { scroll.scrollTo(0, y) }
    }

    private fun askLink() {
        val link = input("YouTube ya video ka link")
        AlertDialog.Builder(this).setTitle("Online link").setView(padded(link)).setPositiveButton("Chalao") { _, _ ->
            Regex("https?://\\S+").find(link.text)?.let { streamLink(it.value) }
        }.show()
    }

    private fun askPublic() {
        val p = getSharedPreferences("party", 0)
        val link = input("https://….ngrok-free.app").apply { setText(p.getString("public", "")) }
        AlertDialog.Builder(this).setTitle("Public link")
            .setMessage("Khali chhodo to app khud public link banati hai. Apna tunnel use karna ho to port 8765 ka https link daalo.")
            .setView(padded(link)).setPositiveButton("Save") { _, _ -> p.edit().putString("public", link.text.toString().trim().trimEnd('/')).apply(); Share.stop() }.show()
    }

    @Deprecated("") override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        val uri = data?.data ?: return
        if (request == 7 && result == RESULT_OK) {
            PlayerActivity.list = listOf(Q("File", uri.toString(), null, "mp4", emptyMap(), false)); PlayerActivity.page = uri.toString()
            startActivity(Intent(this, PlayerActivity::class.java))
        }
    }
}
