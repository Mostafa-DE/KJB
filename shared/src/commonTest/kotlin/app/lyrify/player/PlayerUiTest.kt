package app.lyrify.player

import app.lyrify.library.SongRef
import kotlin.test.Test
import kotlin.test.assertEquals

/** Where the player's bar and lyrics are between the player's reports, on the iPhone as on Android (PlayerViewTest in :app). */
class PlayerUiTest {
    private val item = QueueItem(1, SongRef("/storage/emulated/0/Music/Wren - Lantern.flac"))
    private val queue = Queue("q1", SongsTabSource, listOf(item))
    private val ui = PlayerUi(QueueBook(listOf(queue), "q1"), queue, item, null, playing = true, positionMs = 10_000, at = 1_000, speed = 1.5f, durationMs = 200_000, repeat = Repeat.OFF, library = null)

    @Test
    fun playingMovesOnAtItsSpeed() {
        assertEquals(10_000L, ui.positionAt(1_000))
        assertEquals(13_000L, ui.positionAt(3_000))
    }

    @Test
    fun pausedStaysWhereItWasRead() {
        assertEquals(10_000L, ui.copy(playing = false).positionAt(60_000))
    }

    @Test
    fun neverPastTheSongsLengthNorBeforeItsStart() {
        assertEquals(200_000L, ui.positionAt(1_000_000))
        assertEquals(0L, ui.copy(positionMs = -500, playing = false).positionAt(1_000))
        assertEquals(0L, ui.positionAt(-10_000))
    }

    @Test
    fun aSongOfUnknownLengthIsNotHeldAtZero() {
        assertEquals(1_510_000L, ui.copy(durationMs = TIME_UNSET).positionAt(1_001_000))
        assertEquals(1_510_000L, ui.copy(durationMs = 0).positionAt(1_001_000))
    }
}
