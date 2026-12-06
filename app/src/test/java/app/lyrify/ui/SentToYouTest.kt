package app.lyrify.ui

import androidx.compose.runtime.mutableStateOf
import app.lyrify.downloads.CardAnswer
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampView
import app.lyrify.huddle.Card
import app.lyrify.huddle.CardKind
import app.lyrify.huddle.CardMatcher
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.FileStage
import app.lyrify.huddle.IncomingFile
import app.lyrify.huddle.Received
import app.lyrify.huddle.SongFile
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

    private val ember = CardSong("Ember Road", "Kit Calloway", "Harbour Glass", 200_000)
    private val quay = CardSong("Quay Lights", "Kit Calloway", "Harbour Glass", 200_000)
    private val gull = CardSong("Grey Gull", "Kit Calloway", "Harbour Glass", 200_000)

    private val wrenNew = ReadCard("c1", "wren", opened = false, songs = listOf(lantern, bell))
    private val wrenOpened = ReadCard("c2", "wren", opened = true, songs = listOf(tide))
    private val wrenMissing = ReadCard("c3", "wren", opened = false, songs = emptyList(), missing = listOf(ember))
    private val aukNew = ReadCard("c4", "auk", opened = false, songs = listOf(tide), missing = listOf(quay))
    private val aukMissing = ReadCard("c5", "auk", opened = false, songs = emptyList(), missing = listOf(quay, gull))

    private val file = SongFile("audio:mp3:" + "a1".repeat(32), "mp3", "Zm9vYmFyYmF6cXV4MTIzNA", "kjb-huddle.up.railway.app", 327_680, 1, 9_000_000)

    private fun arriving(friend: String, song: CardSong, stage: FileStage, at: Long = 1) =
        mapOf("f-$at" to IncomingFile("f-$at", friend, song, file.copy(fileId = "f-$at"), stage, at = at))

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
        val yes = readCard(card, CardMatcher(listOf(here, elsewhere), answers = listOf(CardAnswer(loose, elsewhere.path, yes = true))))
        assertEquals(listOf(here, elsewhere), yes.songs)
        assertEquals(listOf(ember), yes.missing)
    }

    @Test
    fun `a song whose file is waiting, coming in or held is on its way, never skipped, alone or with a song that plays`() {
        for (stage in listOf(FileStage.WAITING, FileStage.RECEIVING, FileStage.HELD)) {
            assertEquals("$stage alone", 0 to 1, cardsNote(listOf(wrenMissing), arriving("wren", ember, stage), campAsked = false))
            assertEquals("$stage with a song that plays", 0 to 1, cardsNote(listOf(wrenNew, wrenMissing), arriving("wren", ember, stage), campAsked = false))
        }
    }

    @Test
    fun `a song saved but not yet listed, or with a copy of theirs still to get, is not here yet like its card says, never skipped`() {
        for (stage in listOf(FileStage.SAVED, FileStage.OTHER_COPY)) {
            assertEquals("$stage alone", 0 to 1, cardsNote(listOf(wrenMissing), arriving("wren", ember, stage), campAsked = false))
            assertEquals("$stage with a song that plays", 0 to 1, cardsNote(listOf(wrenNew, wrenMissing), arriving("wren", ember, stage), campAsked = false))
        }
    }

    @Test
    fun `a song not here with no file, or one that could not come, is skipped`() {
        assertEquals(1 to 0, cardsNote(listOf(wrenNew, wrenMissing), emptyMap(), campAsked = false))
        assertEquals(1 to 0, cardsNote(listOf(wrenMissing), arriving("wren", ember, FileStage.FAILED), campAsked = false))
        assertEquals("another friend's file is not theirs", 1 to 0, cardsNote(listOf(wrenMissing), arriving("auk", ember, FileStage.WAITING), campAsked = false))
        assertEquals("the newest file says", 1 to 0, cardsNote(listOf(wrenMissing), arriving("wren", ember, FileStage.WAITING, at = 1) + arriving("wren", ember, FileStage.EXPIRED, at = 2), campAsked = false))
    }

    @Test
    fun `a song on two cards is counted once, and skipped and on its way are said apart`() {
        assertEquals(2 to 0, cardsNote(listOf(aukNew, aukMissing), emptyMap(), campAsked = false))
        assertEquals(2 to 1, cardsNote(listOf(wrenMissing, aukNew, aukMissing), arriving("wren", ember, FileStage.RECEIVING), campAsked = false))
    }

    @Test
    fun `a play the Camp's sheet asks about says nothing and keeps New, as it may be cancelled`() {
        val cards = listOf(wrenNew, wrenMissing, aukMissing)
        assertEquals(0 to 0, cardsNote(cards, arriving("wren", ember, FileStage.WAITING), campAsked = true))
        assertTrue(openedOnPlay(cards, picked = true, campAsked = true).isEmpty())
    }

    @Test
    fun `picking starts only on a ready read with cards, never on one still read again or failed`() {
        val state = SentToYouState(mutableStateOf(null), mutableStateOf(null), mutableStateOf(false), mutableStateOf(false), mutableStateOf(0))
        val read = CardsRead(ReadKey(null, 0, null, setOf("wren"), 0), listOf(wrenNew))
        state.read = CardsReadState(read, ready = false, filter = null)
        assertTrue("its last read still counts and offers Select", state.canPick)
        state.startPicking("c1")
        assertTrue(!state.pickReady && state.picked == null)
        state.read = CardsReadState(read, ready = true, filter = null, failed = true)
        state.startPicking("c1")
        assertTrue(!state.pickReady && state.picked == null)
        state.read = CardsReadState(read, ready = true, filter = null)
        state.startPicking("c1")
        assertEquals(listOf("c1"), state.picked)
    }
}
