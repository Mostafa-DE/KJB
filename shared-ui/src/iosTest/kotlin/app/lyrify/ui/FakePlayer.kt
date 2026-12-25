package app.lyrify.ui

import app.lyrify.books.BookNow
import app.lyrify.library.Library
import app.lyrify.library.SongRef
import app.lyrify.player.CampPicked
import app.lyrify.player.NoPlayback
import app.lyrify.player.PlaybackCommands
import app.lyrify.player.PlayerUi
import app.lyrify.player.PlayerUiPort
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueSource
import app.lyrify.player.Repeat
import app.lyrify.player.ShuffleStep
import app.lyrify.player.Undo
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/** A player that plays nothing and writes down each button's tap in [taps], for the screens' tests on the iPhone. */
internal class FakePlayer : PlayerUiPort, PlaybackCommands by NoPlayback {
    val taps = mutableListOf<String>()

    override val ui = MutableStateFlow<PlayerUi?>(null)
    override val book: StateFlow<QueueBook> = MutableStateFlow(QueueBook())
    override val campPick: StateFlow<CampPicked?> = MutableStateFlow(null)
    override val library: StateFlow<Library?> = MutableStateFlow(null)
    override val toRecent: SharedFlow<Unit> = MutableSharedFlow()
    override val liveCamp = MutableStateFlow<String?>(null)

    override fun playPause() {
        taps += "playPause"
    }

    override fun next() {
        taps += "next"
    }

    override fun previous() {
        taps += "previous"
    }

    override fun seekBy(deltaMs: Long) {
        taps += "seekBy $deltaMs"
    }

    override fun play() {
        taps += "play"
    }

    override fun seekTo(positionMs: Long) {
        taps += "seekTo $positionMs"
    }

    override fun jumpTo(song: SongRef, positionMs: Long) {
        taps += "jumpTo ${song.path} $positionMs"
    }

    override fun cycleRepeat(): Repeat = Repeat.ALL.also { taps += "repeat" }
    override fun cycleShuffle(): ShuffleStep = ShuffleStep.SHUFFLE.also { taps += "shuffle" }

    override fun picked(play: Boolean): CampPicked? = null
    override fun campPickAhead(note: String?, ahead: suspend (List<SongRef>) -> Unit) = Unit
    override fun ownCopy() = Unit
    override fun playAlong(song: SongRef, positionMs: Long, source: QueueSource) {
        taps += "playAlong ${song.path} $positionMs $source"
    }

    override fun saveAsPlaylist(songs: List<SongRef>, name: String, done: (String?) -> Unit) = done(null)
    override suspend fun awaitNothingLoaded() = Unit
    override fun attach() = Unit
    override fun detach() = Unit
    override fun plainShuffle(): Boolean = false
    override fun keepMood(on: Boolean): Boolean = false
    override fun playFrom(songs: List<SongRef>, start: Int, positionMs: Long, source: QueueSource) {
        taps += "playFrom ${songs[start].path} $positionMs $source"
    }

    override fun rename(queueId: String, name: String): Boolean = false
    override fun delete(queueId: String): Undo? = null
    override fun deleteAll(ids: Collection<String>): Undo? = null
    override fun pin(queueId: String, on: Boolean): Boolean = false
    override fun resume(queueId: String) = Unit
    override fun playFromStart(queueId: String) = Unit
    override fun jump(queueId: String, index: Int) = Unit
    override fun toChapter(book: BookNow, index: Int) {
        taps += "toChapter ${book.book.title} $index"
    }

    override fun move(queueId: String, from: Int, to: Int): Boolean = false
    override fun remove(queueId: String, uid: Long): Undo? = null
}
