package app.lyrify.ui

import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampView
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
    private val names = mapOf("wren" to "Wren", "auk" to "Auk")

    private val wrenNew = ReadCard("c1", "wren", opened = false, songs = listOf(lantern, bell), skipped = 0)
    private val wrenOpened = ReadCard("c2", "wren", opened = true, songs = listOf(tide), skipped = 0)
    private val wrenMissing = ReadCard("c3", "wren", opened = false, songs = emptyList(), skipped = 1)
    private val aukNew = ReadCard("c4", "auk", opened = false, songs = listOf(tide), skipped = 1)
    private val aukMissing = ReadCard("c5", "auk", opened = false, songs = emptyList(), skipped = 2)

    @Test
    fun `the header's Play and Shuffle leave every card's New as it is`() {
        assertTrue(openedOnPlay(listOf(wrenNew, wrenOpened, aukNew), picked = false, campAsked = false).isEmpty())
    }

    @Test
    fun `a selection's play marks its unopened cards that play opened, never one with nothing here`() {
        assertEquals(listOf("c1", "c4"), openedOnPlay(listOf(wrenNew, wrenOpened, wrenMissing, aukNew), picked = true, campAsked = false))
    }

    @Test
    fun `a selection's play the Camp's sheet takes marks nothing, as it may never play`() {
        assertTrue(openedOnPlay(listOf(wrenNew, aukNew), picked = true, campAsked = true).isEmpty())
    }

    @Test
    fun `in a Camp Play and Shuffle alike ask the Camp's sheet first, so a selection's play marks nothing`() {
        val source = cardsSource(listOf(wrenNew, aukNew), names, "Huddle")
        assertTrue(campAsks(CampView(CampPhase.LISTENING), source))
        assertTrue(openedOnPlay(listOf(wrenNew, aukNew), picked = true, campAsked = campAsks(CampView(CampPhase.LISTENING), source)).isEmpty())
    }

    @Test
    fun `every play is a friend's card, from the one friend when they all are`() {
        val source = cardsSource(listOf(wrenNew, wrenOpened), names, "Huddle")
        assertEquals(SourceKind.HUDDLE, source.kind)
        assertEquals("Wren", source.name)
    }

    @Test
    fun `cards of several friends play from Huddle, counting only the cards that play`() {
        assertEquals("Huddle", cardsSource(listOf(wrenNew, aukNew), names, "Huddle").name)
        assertEquals("a card with nothing here plays nothing", "Wren", cardsSource(listOf(wrenNew, aukMissing), names, "Huddle").name)
        assertEquals(SourceKind.HUDDLE, cardsSource(listOf(wrenNew, aukNew), names, "Huddle").kind)
    }

    @Test
    fun `every play goes under a selection's key, never one a friend's play or card goes by, and keeps the friend's name`() {
        val source = cardsSource(listOf(wrenNew), names, "Huddle")
        assertEquals(QueueSource(SourceKind.HUDDLE, pickedSource("").key, "Wren"), source)
        assertTrue(!source.key.startsWith("friend:") && !source.key.startsWith("wren:"))
    }

    @Test
    fun `every play gives the Camp all its songs, a friend's filter too`() {
        val refs = listOf(lantern.ref, bell.ref, tide.ref)
        assertEquals(refs, campPickSongs(CampPicked(refs, 0, cardsSource(listOf(wrenNew, aukNew), names, "Huddle"))))
        assertEquals(refs, campPickSongs(CampPicked(refs, 0, cardsSource(listOf(wrenNew, wrenOpened), names, "Huddle"))))
    }

    @Test
    fun `the songs play in card order, each once`() {
        assertEquals(listOf(lantern, bell, tide), songsOf(listOf(wrenNew, wrenOpened, aukNew)))
    }
}
