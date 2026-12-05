package app.lyrify.ui

import app.lyrify.library.song
import app.lyrify.player.CampPicked
import app.lyrify.player.QueueSource
import app.lyrify.player.SourceKind
import app.lyrify.player.pickedSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SentToYouTest {
    private val lantern = song("Music/Harbour Glass/01 Paper Lantern.mp3")
    private val bell = song("Music/Harbour Glass/02 Brass Bell.mp3")
    private val tide = song("Music/Slow Tide/01 Slow Tide.mp3")
    private val names = mapOf("wren" to "Wren", "milo" to "Milo")

    private val wrenNew = ReadCard("c1", "wren", opened = false, songs = listOf(lantern, bell), skipped = 0)
    private val wrenOpened = ReadCard("c2", "wren", opened = true, songs = listOf(tide), skipped = 0)
    private val wrenMissing = ReadCard("c3", "wren", opened = false, songs = emptyList(), skipped = 1)
    private val miloNew = ReadCard("c4", "milo", opened = false, songs = listOf(tide), skipped = 1)
    private val miloMissing = ReadCard("c5", "milo", opened = false, songs = emptyList(), skipped = 2)

    @Test
    fun `the header's Play and Shuffle leave every card's New as it is`() {
        assertTrue(openedOnPlay(listOf(wrenNew, wrenOpened, miloNew), picked = false, campAsked = false).isEmpty())
    }

    @Test
    fun `a selection's play marks its unopened cards that play opened, never one with nothing here`() {
        assertEquals(listOf("c1", "c4"), openedOnPlay(listOf(wrenNew, wrenOpened, wrenMissing, miloNew), picked = true, campAsked = false))
    }

    @Test
    fun `a selection's play the Camp's sheet takes marks nothing, as it may never play`() {
        assertTrue(openedOnPlay(listOf(wrenNew, miloNew), picked = true, campAsked = true).isEmpty())
    }

    @Test
    fun `every play is a friend's card, from the one friend when they all are`() {
        val source = cardsSource(listOf(wrenNew, wrenOpened), names, "Huddle", filter = null, picked = false)
        assertEquals(SourceKind.HUDDLE, source.kind)
        assertEquals("Wren", source.name)
    }

    @Test
    fun `cards of several friends play from Huddle, counting only the cards that play`() {
        assertEquals("Huddle", cardsSource(listOf(wrenNew, miloNew), names, "Huddle", filter = null, picked = true).name)
        assertEquals("a card with nothing here plays nothing", "Wren", cardsSource(listOf(wrenNew, miloMissing), names, "Huddle", filter = null, picked = true).name)
        assertEquals(SourceKind.HUDDLE, cardsSource(listOf(wrenNew, miloNew), names, "Huddle", filter = null, picked = false).kind)
    }

    @Test
    fun `a friend's filter plays under a key of its own, never one a friend's play or card goes by`() {
        val source = cardsSource(listOf(wrenNew), names, "Huddle", filter = "wren", picked = false)
        assertEquals(QueueSource(SourceKind.HUDDLE, "cards:wren", "Wren"), source)
        assertTrue(!source.key.startsWith("friend:") && !source.key.startsWith("wren:"))
    }

    @Test
    fun `everyone's and a selection's play still give the Camp all their songs, a friend's filter its first`() {
        val refs = listOf(lantern.ref, bell.ref, tide.ref)
        val everyone = cardsSource(listOf(wrenNew, miloNew), names, "Huddle", filter = null, picked = false)
        val selection = cardsSource(listOf(wrenNew), names, "Huddle", filter = "wren", picked = true)
        val friend = cardsSource(listOf(wrenNew), names, "Huddle", filter = "wren", picked = false)
        assertEquals(pickedSource("").key, everyone.key)
        assertEquals(refs, campPickSongs(CampPicked(refs, 0, everyone)))
        assertEquals(refs, campPickSongs(CampPicked(refs, 0, selection)))
        assertEquals(listOf(lantern.ref), campPickSongs(CampPicked(refs, 0, friend)))
    }

    @Test
    fun `the songs play in card order, each once`() {
        assertEquals(listOf(lantern, bell, tide), songsOf(listOf(wrenNew, wrenOpened, miloNew)))
    }
}
