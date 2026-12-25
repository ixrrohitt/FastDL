package app.dl
import android.app.*
import android.content.*
import android.widget.Toast

fun Context.padded(v: android.view.View) = column().apply { addView(v) }
fun newRoomCode() = java.security.SecureRandom().let { r -> (1..8).map { "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"[r.nextInt(32)] }.joinToString("") }
fun Context.userName() = getSharedPreferences("party", 0).getString("name", "")!!
fun Context.copy(t: String) { getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("text", t)); Toast.makeText(this, "Copy ho gaya", Toast.LENGTH_SHORT).show() }

private fun Activity.openRoom(code: String, owner: Boolean) {
    val app = applicationContext
    Party.start(code, owner) { Toast.makeText(app, it, Toast.LENGTH_LONG).show() }
}

fun Activity.partyMenu() {
    val room = Intent(this, RoomActivity::class.java)
    if (Party.active) return startActivity(room)
    val name = input("Tumhara naam").apply { setText(userName()) }
    fun remember() {
        Party.name = name.text.toString().trim().take(20).ifEmpty { "Dost" }
        getSharedPreferences("party", 0).edit().putString("name", Party.name).apply()
    }
    AlertDialog.Builder(this).setTitle("Watch party").setView(padded(name))
        .setPositiveButton("Room banao") { _, _ -> remember(); openRoom(newRoomCode(), true); startActivity(room) }
        .setNegativeButton("Join karo") { _, _ ->
            remember()
            val code = input("Room code")
            AlertDialog.Builder(this).setTitle("Room join").setView(padded(code)).setPositiveButton("Join") { _, _ ->
                openRoom(code.text.toString().trim().uppercase(), false); startActivity(room)
            }.show()
        }.show()
}

/** A link that is itself a media file or stream (whatever its name looks like), or null for a web page. Network call. */
fun directQ(u: String, h: Map<String, String>): Q? = runCatching {
    val c = Engine.open(u, h, "bytes=0-0")
    val code = c.responseCode
    val type = c.contentType.orEmpty().lowercase()
    val name = android.webkit.URLUtil.guessFileName(c.url.toString(), c.getHeaderField("Content-Disposition"), type.substringBefore(';'))
    c.disconnect()
    val ext = when { "mpegurl" in type -> "m3u8"; "dash+xml" in type -> "mpd"; else -> name.substringAfterLast('.', "").lowercase() }
    val media = type.startsWith("video") || type.startsWith("audio") || ext in listOf("mp4", "mkv", "webm", "m4v", "mov", "ts", "avi", "mp3", "m4a", "m3u8", "mpd")
    if (code in 200..299 && "text/html" !in type && media) Q("File: $name", u, null, ext, h, ext != "mpd") else null
}.getOrNull()

/** Play a link right away without downloading; web pages go through the quality list instead. */
fun Activity.streamLink(u: String, extra: Map<String, String> = emptyMap()) {
    if (Party.active && !Party.owner) Party.leave()
    Toast.makeText(this, "Stream khul rahi hai…", Toast.LENGTH_SHORT).show()
    val h = mapOf("User-Agent" to android.webkit.WebSettings.getDefaultUserAgent(this)) + extra
    Thread {
        val q = directQ(u, h)
        runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            if (q == null) Fetch.run(this, u)
            else { PlayerActivity.list = listOf(q); PlayerActivity.page = u; startActivity(Intent(this, PlayerActivity::class.java)) }
        }
    }.start()
}
