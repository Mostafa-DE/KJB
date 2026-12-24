package app.lyrify.ui

import app.lyrify.downloads.CardAnswer
import app.lyrify.huddle.Card
import app.lyrify.huddle.CardKind
import app.lyrify.huddle.CardMatcher
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.Received
import app.lyrify.huddle.cardMatcher
import app.lyrify.library.song
import org.junit.Assert.assertEquals
import org.junit.Test

/** The case of Sent to you that reads :app's card matcher; the rest are shared-ui's SentToYouTest, on both phones. */
class SentToYouTest {
    private val ember = CardSong("Ember Road", "Kit Calloway", "Harbour Glass", 200_000)

    @Test
    fun `a song found plays, a Maybe answered yes plays, a Maybe not answered is neither played nor missing`() {
        val here = song("Music/Harbour Glass/01 Paper Lantern.mp3", title = "Paper Lantern", album = "Harbour Glass")
        val elsewhere = song("Music/Odds/Brass Bell.mp3", title = "Brass Bell", album = "Odds and Ends")
        val found = CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 200_000)
        val loose = CardSong("Brass Bell", "Kit Calloway", "Harbour Glass", 200_000)
        val card = Received("c9", "wren", 1_000, Card(CardKind.ALBUM, listOf(found, loose, ember), name = "Harbour Glass"))
        val unanswered = readCard(card, CardMatcher(listOf(here, elsewhere)))
        assertEquals(listOf(here), unanswered.songs)
        assertEquals("only a song not here is missing", listOf(ember), unanswered.missing)
        val yes = readCard(card, cardMatcher(listOf(here, elsewhere), answers = listOf(CardAnswer(loose, elsewhere.path, yes = true))))
        assertEquals(listOf(here, elsewhere), yes.songs)
        assertEquals(listOf(ember), yes.missing)
    }
}
