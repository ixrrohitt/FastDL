package app.dl
import android.app.*
import android.content.Intent
import android.os.*
import android.widget.*

class RoomActivity : Activity() {
    private val tick = Handler(Looper.getMainLooper())
    private var shown = ""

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
        if (state == shown) return
        shown = state
        val page = column()
        page.addView(column().apply {
            background = box("HERO")
            addView(text(if (Party.owner) "Tum host ho" else "Guest", 13f))
            addView(text(if (Party.connected) Party.code else "Connecting…", 34f, true))
            addView(text("Code dabakar copy karo", 13f))
            setOnClickListener { if (Party.connected) copy(Party.code) }
        })
        fun row(label: String, vararg actions: Pair<String, () -> Unit>) = page.addView(LinearLayout(this).apply {
            background = box("#FFFDF7"); gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(dp(14), dp(8), dp(8), dp(8))
            addView(text(label, 15f, true), LinearLayout.LayoutParams(0, -2, 1f))
            actions.forEach { (t, go) -> addView(pill(t, if (t == "Haan") "#FFD6A5" else "#FFFDF7", go), LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) }) }
        }, gap())
        if (Party.owner) Party.pending.toList().forEach { (who, n) -> row("$n andar aana chahta hai", "Haan" to { Party.approve(who) }, "Nahi" to { Party.remove(who) }) }
        if (!Party.owner && !Party.approved) page.addView(text("Host ki ijazat ka intezaar…", 16f), gap())
        page.addView(text("Members", 17f, true), gap())
        if (Party.owner) row("${Party.name}  ·  Host")
        Party.members.toList().forEach { (who, n) -> if (Party.owner) row(n, "Nikalo" to { Party.remove(who) }) else row(n) }
        fun button(t: String, color: String, go: () -> Unit) = page.addView(pill(t, color, go), gap())
        if (Party.owner) {
            button("Online link chalao", "#FFD6A5") { askLink() }
            button("Phone ki video chalao", "#FFFDF7") { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("video/*"), 7) }
            button("Guest control: ${if (Party.guestControl) "On" else "Off"}", "#FFFDF7") { Party.guestControl = !Party.guestControl; Party.publish() }
            button("Auto approve: ${if (Party.autoApprove) "On" else "Off"}", "#FFFDF7") { Party.autoApprove = !Party.autoApprove }
            button("Apna public link (optional)", "#FFFDF7") { askPublic() }
        } else if (Party.approved) button("Video dekho", "#FFD6A5") { PlayerActivity.list = emptyList(); PlayerActivity.page = ""; startActivity(Intent(this, PlayerActivity::class.java)) }
        button(if (Party.owner) "Room band karo" else "Room chhodo", "#FFADAD") { Party.leave(); Share.stop(); finish() }
        setContentView(ScrollView(this).apply { addView(page); setBackgroundColor(PAPER); fitsSystemWindows = true })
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
