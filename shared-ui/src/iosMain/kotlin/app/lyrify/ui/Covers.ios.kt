package app.lyrify.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import app.lyrify.library.SongPicture
import app.lyrify.player.CoverFound
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex

/** The iPhone's covers until the loader: none, so every song shows the default cover. */
internal object IosCovers : FileCovers()

@Suppress("unused") // the loader's
internal open class FileCovers(
    private val bytesMax: Int = COVER_BYTES,
    private val find: (String) -> SongPicture? = SongPicture.Companion::of,
    private val read: (SongPicture) -> CoverFound<ByteArray>? = SongPicture::read,
) : CoverPort {
    override val versions: StateFlow<Map<String, Int>> = MutableStateFlow(emptyMap())

    internal val bytes = 0

    internal val scaling = Mutex()

    @Composable
    override fun Cover(model: Any, at: CoverAt, modifier: Modifier) = Unit

    @Composable
    override fun backdropReady(art: SongArt): Boolean = false

    @Composable
    override fun ReadAhead(covers: List<SongArt>, playerPx: Int, barPx: Int) = Unit

    internal companion object {
        const val COVER_BYTES = 64_000_000
    }
}
