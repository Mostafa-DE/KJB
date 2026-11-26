package app.lyrify.player

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import app.lyrify.huddle.RecordSource

@UnstableApi
class ReceivedFileDataSource(private val sources: (String) -> RecordSource?) : BaseDataSource(false) {
    override fun open(dataSpec: DataSpec): Long = 0

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = 0

    override fun getUri(): Uri? = null

    override fun close() = Unit

    class Factory(private val sources: (String) -> RecordSource?) : DataSource.Factory {
        override fun createDataSource(): DataSource = ReceivedFileDataSource(sources)
    }
}
