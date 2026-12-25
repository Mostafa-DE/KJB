package app.lyrify.ui

import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampView
import app.lyrify.huddle.Card
import app.lyrify.huddle.CardKind
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.FileStage
import app.lyrify.huddle.IncomingFile
import app.lyrify.huddle.Messages
import app.lyrify.huddle.Received
import app.lyrify.huddle.SongFile
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.player.CampPicked
import app.lyrify.player.QueueSource
import app.lyrify.player.SourceKind
import app.lyrify.player.pickedSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Sent to you's rules, on both phones. The case that reads :app's card matcher is :app's SentToYouTest. */
class SentToYouTest {
    /** A made-up song at [path] on the phone's main volume, as :app's LibraryFakes make one. */
    private fun song(path: String) = Song(
        SongRef("/storage/emulated/0/$path"), path.substringAfterLast('/').substringBeforeLast('.'), "Kit Calloway", null, null, 200_000, null, null,
        null, null, path.substringBeforeLast('/') + "/", null, null, 4_000_000, "audio/mpeg",
    )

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
    fun theHeadersPlayAndShuffleLikeASelectionsPlayMarkTheUnopenedCardsThatPlayOpenedNeverOneWithNothingHere() {
        val cards = listOf(wrenNew, wrenOpened, wrenMissing, aukNew)
        assertEquals(listOf("c1", "c4"), openedOnPlay(cards, songsOf(cards).map { it.ref }))
    }

    @Test
    fun of12CardsPlayedIntoACampThe2PastTheSongsItTakesKeepNew() {
        val cards = (1..12).map { ReadCard("c$it", "wren", opened = false, songs = listOf(song("Music/Made up/Song $it.mp3"))) }
        val taken = songsOf(cards).map { it.ref }.distinctBy { it.path }.take(Messages.CAMP_ADD_MAX)
        assertEquals((1..10).map { "c$it" }, openedOnPlay(cards, taken))
    }

    @Test
    fun inACampPlayAndShuffleAlikeAskTheCampsSheetFirst() {
        assertTrue(campAsks(CampView(CampPhase.LISTENING), cardsSource(listOf(wrenNew, aukNew), names, "Huddle")))
    }

    @Test
    fun everyPlayIsAFriendsCardFromTheOneFriendWhenTheyAllAre() {
        val source = cardsSource(listOf(wrenNew, wrenOpened), names, "Huddle")
        assertEquals(SourceKind.HUDDLE, source.kind)
        assertEquals("Wren", source.name)
    }

    @Test
    fun cardsOfSeveralFriendsPlayFromHuddleCountingOnlyTheCardsThatPlay() {
        assertEquals("Huddle", cardsSource(listOf(wrenNew, aukNew), names, "Huddle").name)
        assertEquals("Wren", cardsSource(listOf(wrenNew, aukMissing), names, "Huddle").name, "a card with nothing here plays nothing")
        assertEquals(SourceKind.HUDDLE, cardsSource(listOf(wrenNew, aukNew), names, "Huddle").kind)
    }

    @Test
    fun everyPlayGoesUnderASelectionsKeyNeverOneAFriendsPlayOrCardGoesByAndKeepsTheFriendsName() {
        val source = cardsSource(listOf(wrenNew), names, "Huddle")
        assertEquals(QueueSource(SourceKind.HUDDLE, pickedSource("").key, "Wren"), source)
        assertTrue(!source.key.startsWith("friend:") && !source.key.startsWith("wren:"))
    }

    @Test
    fun everyPlayGivesTheCampAllItsSongsAFriendsFilterToo() {
        val refs = listOf(lantern.ref, bell.ref, tide.ref)
        assertEquals(refs, campPickSongs(CampPicked(refs, 0, cardsSource(listOf(wrenNew, aukNew), names, "Huddle"))))
        assertEquals(refs, campPickSongs(CampPicked(refs, 0, cardsSource(listOf(wrenNew, wrenOpened), names, "Huddle"))))
    }

    @Test
    fun theSongsPlayInCardOrderEachOnce() {
        assertEquals(listOf(lantern, bell, tide), songsOf(listOf(wrenNew, wrenOpened, aukNew)))
    }

    private fun note(cards: List<ReadCard>, incoming: Map<String, IncomingFile>, plays: (String) -> Boolean = { true }) = cardsNote(cards, incoming, plays)

    @Test
    fun aSongStillOnTheServerThatThisPhoneCannotPlayIsSkippedNotOnItsWay() {
        for (stage in listOf(FileStage.HELD, FileStage.OTHER_COPY)) {
            val file = arriving("wren", ember, stage)
            assertEquals(1 to 0, note(listOf(wrenMissing), file) { it != file.values.single().file.ext }, "$stage")
        }
    }

    @Test
    fun aSongWhoseFileIsWaitingComingInOrHeldIsOnItsWayNeverSkippedAloneOrWithASongThatPlays() {
        for (stage in listOf(FileStage.WAITING, FileStage.RECEIVING, FileStage.HELD)) {
            assertEquals(0 to 1, note(listOf(wrenMissing), arriving("wren", ember, stage)), "$stage alone")
            assertEquals(0 to 1, note(listOf(wrenNew, wrenMissing), arriving("wren", ember, stage)), "$stage with a song that plays")
        }
    }

    @Test
    fun aSongSavedButNotYetListedOrWithACopyOfTheirsStillToGetIsNotHereYetLikeItsCardSaysNeverSkipped() {
        for (stage in listOf(FileStage.SAVED, FileStage.OTHER_COPY)) {
            assertEquals(0 to 1, note(listOf(wrenMissing), arriving("wren", ember, stage)), "$stage alone")
            assertEquals(0 to 1, note(listOf(wrenNew, wrenMissing), arriving("wren", ember, stage)), "$stage with a song that plays")
        }
    }

    @Test
    fun aSongNotHereWithNoFileOrOneThatCouldNotComeIsSkipped() {
        assertEquals(1 to 0, note(listOf(wrenNew, wrenMissing), emptyMap()))
        assertEquals(1 to 0, note(listOf(wrenMissing), arriving("wren", ember, FileStage.FAILED)))
        assertEquals(1 to 0, note(listOf(wrenMissing), arriving("auk", ember, FileStage.WAITING)), "another friend's file is not theirs")
        fun saved(path: String) = arriving("wren", ember, FileStage.SAVED).mapValues { it.value.copy(saved = path) }
        for (ending in listOf("opus", "oga")) assertEquals(1 to 0, note(listOf(wrenMissing), saved("kjb-docs:/Ember.$ending")), "saved, and the iPhone can't play .$ending")
        assertEquals(0 to 1, note(listOf(wrenMissing), saved("/storage/emulated/0/Music/kjb/Ember.opus")), "Android plays it, so it is on its way")
        assertEquals(1 to 0, note(listOf(wrenMissing), arriving("wren", ember, FileStage.WAITING, at = 1) + arriving("wren", ember, FileStage.EXPIRED, at = 2)), "the newest file says")
    }

    @Test
    fun aSongOnTwoCardsIsCountedOnceAndSkippedAndOnItsWayAreSaidApart() {
        assertEquals(2 to 0, note(listOf(aukNew, aukMissing), emptyMap()))
        assertEquals(2 to 1, note(listOf(wrenMissing, aukNew, aukMissing), arriving("wren", ember, FileStage.RECEIVING)))
    }

    @Test
    fun pickingStartsOnlyOnAReadyReadWithCardsNeverOnOneStillReadAgainOrFailed() {
        val picked = mutableStateOf<List<String>?>(null)
        fun state(read: CardsReadState) = SentToYouState(mutableStateOf(null), picked, mutableStateOf(false), mutableStateOf(false), mutableIntStateOf(0), read, read)
        val read = CardsRead(ReadKey(null, 0, null, setOf("wren"), 0), listOf(wrenNew))
        val again = state(CardsReadState(read, ready = false, filter = null))
        assertTrue(again.canPick, "its last read still counts and offers Select")
        again.startPicking("c1")
        assertTrue(!again.pickReady && picked.value == null)
        val failed = state(CardsReadState(read, ready = true, filter = null, failed = true))
        failed.startPicking("c1")
        assertTrue(!failed.pickReady && picked.value == null)
        val ready = state(CardsReadState(read, ready = true, filter = null))
        ready.startPicking("c1")
        assertEquals(listOf("c1"), picked.value)
        assertEquals(1, ready.pickOf("c1"))
        assertNull(ready.pickOf("c2"))
    }

    @Test
    fun aPageOfCardsThatCannotBeReadSaysSoWithRetryAtOnceAndNeverThatThereAreNoCards() {
        val read = CardsReadState(CardsRead(ReadKey(null, 0, null, setOf("wren"), 0), listOf(wrenNew)), ready = true, filter = null)
        val state = SentToYouState(mutableStateOf(null), mutableStateOf(null), mutableStateOf(false), mutableStateOf(false), mutableIntStateOf(0), read, read)
        val failed = Pages<Received>(null, failed = true)
        assertTrue(state.notRead(failed))
        assertTrue(state.emptyWaits(failed), "the header and its Retry stay")
        assertTrue(state.notRead(Pages(listOf(Received("c1", "wren", 1_000, Card(CardKind.SONG, listOf(ember)))), failed = true)), "the rows read before stay under it")
        assertFalse(state.notRead(Pages(emptyList())))
    }

    @Test
    fun picksRestoredAfterATurnOfThePhoneKeepTheSelectionBarWhileTheCardsAreReadAgain() {
        val state = SentToYouState(mutableStateOf(null), mutableStateOf(listOf("c2", "c1")), mutableStateOf(false), mutableStateOf(false), mutableIntStateOf(0), CardsReadState(null, false, null), CardsReadState(null, false, null))
        assertTrue(state.selecting)
        assertEquals(2, state.pickOf("c1"))
    }
}
