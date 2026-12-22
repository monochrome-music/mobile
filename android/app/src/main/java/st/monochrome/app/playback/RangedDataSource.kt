package st.monochrome.app.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import kotlin.math.min

class RangedDataSource private constructor(private val source: DataSource, private val enabled: () -> Boolean) : DataSource {
    private var spec: DataSpec? = null
    private var ranged = false
    private var position = 0L
    private var left = 0L
    private var chunk = 0L

    override fun addTransferListener(transferListener: TransferListener) = source.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long {
        val length = source.open(dataSpec)
        spec = dataSpec
        position = 0
        left = length
        chunk = CHUNK
        ranged = length != C.LENGTH_UNSET.toLong() && length > CHUNK && enabled()
        return length
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (!ranged || length == 0) return source.read(buffer, offset, length)
        if (left == 0L) return C.RESULT_END_OF_INPUT
        if (chunk == 0L) {
            source.close()
            chunk = min(CHUNK, left)
            source.open(checkNotNull(spec).subrange(position, chunk))
        }
        val n = source.read(buffer, offset, min(length.toLong(), chunk).toInt())
        if (n > 0) {
            position += n
            left -= n
            chunk -= n
        }
        return n
    }

    override fun getUri(): Uri? = source.uri

    override fun getResponseHeaders(): Map<String, List<String>> = source.responseHeaders

    override fun close() {
        spec = null
        source.close()
    }

    class Factory(private val source: DataSource.Factory, private val enabled: () -> Boolean) : DataSource.Factory {
        override fun createDataSource(): DataSource = RangedDataSource(source.createDataSource(), enabled)
    }

    private companion object {
        const val CHUNK = 2L * 1024 * 1024
    }
}
