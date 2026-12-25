package app.dl
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.*
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.stream.*
import java.net.*

/** YouTube without Python: NewPipeExtractor running on the JVM. */
object Tube : Downloader() {
    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"
    init { NewPipe.init(this) }

    override fun execute(r: Request): Response {
        val c = URL(r.url()).openConnection() as HttpURLConnection
        c.requestMethod = r.httpMethod(); c.connectTimeout = 10000; c.readTimeout = 15000
        c.setRequestProperty("User-Agent", UA)
        r.headers().forEach { (k, v) -> v.forEachIndexed { i, x -> if (i == 0) c.setRequestProperty(k, x) else c.addRequestProperty(k, x) } }
        r.dataToSend()?.let { d -> c.doOutput = true; c.outputStream.use { it.write(d) } }
        val code = c.responseCode
        if (code == 429) throw ReCaptchaException("YouTube rate limit (429)", r.url())
        val body = (if (code >= 400) c.errorStream else c.inputStream)?.bufferedReader()?.use { it.readText() } ?: ""
        return Response(code, c.responseMessage, c.headerFields.filterKeys { it != null }, body, c.url.toString())
    }

    fun canonical(u: String) = Regex("(?:[?&]v=|youtu\\.be/|/shorts/|/live/|/embed/)([\\w-]{11})").find(u)
        ?.takeIf { "youtu" in u }?.let { "https://www.youtube.com/watch?v=${it.groupValues[1]}" } ?: u

    private fun res(v: VideoStream) = v.resolution.substringBefore('p').toIntOrNull() ?: v.height

    fun search(q: String): List<Song> {
        val x = ServiceList.YouTube.getSearchExtractor(q, listOf("music_songs"), "")
        x.fetchPage()
        return x.initialPage.items.filterIsInstance<StreamInfoItem>().map { Song(it.name, it.uploaderName.orEmpty(), it.duration, it.url) }
    }

    fun info(url: String): Info {
        val s = StreamInfo.getInfo(ServiceList.YouTube, canonical(url))
        val h = mapOf("User-Agent" to UA)
        fun usable(x: Stream) = x.isUrl && x.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && x.format != null
        val audios = s.audioStreams.filter { usable(it) }.sortedWith(compareByDescending<AudioStream> { it.audioTrackType?.name == "ORIGINAL" }.thenByDescending { it.averageBitrate })
        val out = mutableListOf<Q>()
        val seen = mutableSetOf<Int>()
        (s.videoStreams.map { it to true } + s.videoOnlyStreams.map { it to false })
            .filter { usable(it.first) }.sortedByDescending { res(it.first) * 10 + if (it.second) 1 else 0 }
            .forEach { (v, muxed) ->
                val ext = v.format!!.suffix
                var audio: String? = null
                if (!muxed) {
                    val codec = v.codec ?: ""
                    if (!(ext == "mp4" && codec.startsWith("avc")) && !(ext == "webm" && codec.startsWith("vp"))) return@forEach
                    audio = audios.firstOrNull { it.format!!.suffix == if (ext == "mp4") "m4a" else "webm" }?.content ?: return@forEach
                }
                val p = res(v)
                val tracks = if (muxed) emptyList() else audios.filter { it.format!!.suffix == if (ext == "mp4") "m4a" else "webm" }
                    .distinctBy { it.audioTrackId ?: "" }.take(9)
                    .map { (it.audioTrackName ?: it.audioLocale?.displayLanguage ?: "Original") to it.content }
                if (seen.add(p)) out += Q("🎬  ${if (p > 0) "${p}p" else "Video"}  $ext", v.content, audio, ext, h, tracks = tracks)
            }
        audios.distinctBy { it.format!!.suffix }.forEach { out += Q("🎵  Audio ${it.format!!.suffix}", it.content, null, it.format!!.suffix, h) }
        check(out.isNotEmpty()) { "No streams" }
        val title = s.name.replace(Regex("[\\\\/:*?\"<>|\\n]"), "_").take(80)
        return Info(title, out, s.thumbnails.lastOrNull()?.url ?: "", "%d:%02d".format(s.duration / 60, s.duration % 60))
    }
}
