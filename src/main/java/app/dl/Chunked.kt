package app.dl
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener

/** YouTube's servers choke on one open-ended request, so ask for small ranges like the download engine does. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class Chunked(private val up: DataSource) : DataSource {
    private var spec: DataSpec? = null
    private var pos = 0L
    private var end = 0L
    private var left = 0L

    override fun addTransferListener(listener: TransferListener) = up.addTransferListener(listener)
    override fun getUri(): Uri? = up.uri
    override fun getResponseHeaders() = up.responseHeaders
    override fun close() { spec = null; up.close() }

    override fun open(dataSpec: DataSpec): Long {
        val total = if (dataSpec.uri.host?.endsWith("googlevideo.com") == true) dataSpec.uri.getQueryParameter("clen")?.toLongOrNull() else null
        if (total == null) { spec = null; return up.open(dataSpec) }
        spec = dataSpec; pos = dataSpec.position
        end = if (dataSpec.length == C.LENGTH_UNSET.toLong()) total else minOf(total, pos + dataSpec.length)
        if (pos < end) next()
        return maxOf(0L, end - pos)
    }

    private fun next() {
        up.close()
        left = minOf(2L shl 20, end - pos)
        up.open(spec!!.buildUpon().setPosition(pos).setLength(left).build())
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (spec == null) return up.read(buffer, offset, length)
        if (pos >= end) return C.RESULT_END_OF_INPUT
        if (left <= 0) next()
        val n = up.read(buffer, offset, minOf(length.toLong(), left).toInt())
        if (n > 0) { pos += n; left -= n }
        return n
    }
}
