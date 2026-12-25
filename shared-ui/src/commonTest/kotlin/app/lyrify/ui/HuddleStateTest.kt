package app.lyrify.ui

import app.lyrify.huddle.CardSong
import app.lyrify.huddle.FileStage
import app.lyrify.huddle.Friend
import app.lyrify.huddle.FriendPlay
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.IncomingFile
import app.lyrify.huddle.Match
import app.lyrify.huddle.Message
import app.lyrify.huddle.NowCover
import app.lyrify.huddle.NowState
import app.lyrify.huddle.SongFile
import app.lyrify.huddle.Want
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Huddle's state helpers, the part that runs on the iPhone: :app's HuddleScreenTest cases for them, made-up names only. */
class HuddleStateTest {
    private val lantern = CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 200_000)
    private val bell = CardSong("Brass Bell", "Kit Calloway", "Harbour Glass", 180_000)
    private val mine = Song(
        SongRef("/storage/emulated/0/Music/Kit Calloway/Paper Lantern.mp3"), "Paper Lantern", "Kit Calloway", null, null, 200_000, null, null,
        null, null, "/storage/emulated/0/Music/Kit Calloway", null, null, 4_000_000, "audio/mpeg",
    )

    private fun friend(id: String, name: String, lastSentAt: Long? = null, rename: String? = null) =
        Friend(id, name, "out-$id", "in-$id", "ok", "ik", "join-$id", addedAt = 1, rename = rename, lastSentAt = lastSentAt)

    /** A friend's now: [song] in [state] at [positionMs], told [at]. */
    private fun told(song: CardSong, state: NowState, at: Long, positionMs: Long = 0) = Message.Now("n-$at", at, song, state, positionMs)

    @Test
    fun theFriendsRowAndListeningNowPutFriendsInOneOrder() {
        val now = 10_000_000L
        val state = HuddleState(
            friends = listOf(
                friend("f1", "Wren"),
                friend("f2", "Juniper"),
                friend("f3", "Kestrel"),
                friend("f4", "Rook").copy(lastPlayed = now - 5_000),
                friend("f5", "Moss").copy(lastPlayed = now - 3_600_000),
                friend("f6", "Avocet").copy(lastPlayed = now - 3_600_000),
                friend("f8", "Alder"),
                friend("f7", "Alder"),
                friend("f9", "Bracken"),
            ),
            plays = listOf(FriendPlay("f9", now - 7_200_000, lantern), FriendPlay("f9", now - 600_000, bell), FriendPlay("f5", now - 1_000, bell)),
            live = mapOf(
                "f1" to told(lantern, NowState.PLAYING, now - 1_000, positionMs = 150_000),
                "f2" to told(bell, NowState.PLAYING, now - 1_000, positionMs = 1_000),
                "f3" to told(bell, NowState.PLAYING, now - 1_000, positionMs = 2_000),
                "f4" to told(lantern, NowState.PAUSED, now - 5_000, positionMs = 50_000),
            ),
            playingSince = mapOf("f1" to now - 10_000, "f2" to now - 60_000, "f3" to now - 60_000),
        )
        assertEquals(listOf("f2", "f3", "f1", "f4", "f9", "f6", "f5", "f7", "f8"), faceOrder(state, friendsNow(state, now)).map { it.friend.id })
    }

    @Test
    fun sendToAFriendListsTheOneYouSentToLastFirstThenTheRestByName() {
        val rook = friend("f1", "rook")
        val juniper = friend("f2", "Juniper", lastSentAt = 10)
        val wren = friend("f3", "Zeffle", rename = "Wren", lastSentAt = 20)
        val avocet = friend("f4", "Avocet")
        assertEquals(listOf(wren, juniper, avocet, rook), sendOrder(listOf(rook, juniper, wren, avocet)))
    }

    @Test
    fun friendsPlayingNowComeFirstThenEveryoneByTheirLatestPlayThenByName() {
        val now = 10_000_000L
        val state = HuddleState(
            friends = listOf(
                friend("f1", "Wren"), friend("f2", "Juniper"), friend("f3", "Rook"), friend("f4", "Avocet"), friend("f5", "Moss"), friend("f6", "Birch"),
                friend("f7", "Fern"), friend("f8", "Sorrel"), friend("f9", "Larch"),
            ),
            plays = listOf(
                FriendPlay("f1", now - 100_000, lantern),
                FriendPlay("f2", now - 30_000, bell),
                FriendPlay("f3", now - 900_000, bell),
                FriendPlay("f4", now - 600_000, lantern),
                FriendPlay("f8", now - 60_000, lantern),
            ),
            live = mapOf(
                "f1" to told(lantern, NowState.PLAYING, now - 40_000, positionMs = 60_000),
                "f2" to told(bell, NowState.PLAYING, now - 20_000, positionMs = 10_000),
                "f7" to told(bell, NowState.PAUSED, now - 50_000, positionMs = 120_000),
                "f9" to told(lantern, NowState.PAUSED, now - 5_000, positionMs = 10_000),
            ),
        )
        assertEquals(listOf("f2", "f1", "f9", "f8", "f7", "f4", "f3", "f6", "f5"), friendsNow(state, now).map { it.friend.id })
        assertEquals(listOf(true, true, false, false, false, false, false, false, false), friendsNow(state, now).map { it.playing })
        assertEquals(listOf(false, false, true, false, true, false, false, false, false), friendsNow(state, now).map { it.paused })
    }

    @Test
    fun aFriendsPlaceInTheirSongIsFromWhenItStartedAndNeverInItsLastSeconds() {
        val play = FriendPlay("f1", 1_000_000, lantern)
        assertEquals(72_000L, playAlongMs(play, 1_072_000))
        assertEquals(0L, playAlongMs(play, 999_000), "a clock a little behind theirs")
        assertEquals(lantern.durationMs - 10_000, playAlongMs(play, 1_000_000 + 250_000), "never in its last 10 s")
        assertEquals(0L, playAlongMs(play.copy(song = lantern.copy(durationMs = 0)), 1_072_000), "no length known: from the top")
    }

    @Test
    fun aFriendsSongPlaysOnlyWhenItIsYoursAndAsksIsThisTheSongForALooseMatch() {
        assertEquals(PeekOffer.Waiting, peekOffer(null, null))
        assertEquals(PeekOffer.Play(mine), peekOffer(Match.Found(mine), null))
        assertEquals(PeekOffer.Ask(mine), peekOffer(Match.Maybe(mine), null))
        assertEquals(PeekOffer.Play(mine), peekOffer(Match.Maybe(mine), true))
        assertEquals(PeekOffer.Missing, peekOffer(Match.Maybe(mine), false))
        assertEquals(PeekOffer.Missing, peekOffer(Match.Missing, null))
    }

    @Test
    fun getAFriendsCopyIsOfferedWaitsForTheirPhoneSaysNotHereOrFollowsTheirFile() {
        val wren = friend("f1", "Wren").copy(level = 2)
        val file = SongFile("audio:mp3:" + "a1".repeat(32), "mp3", "Zm9vYmFyYmF6cXV4MTIzNA", "kjb-huddle.up.railway.app", 1_000, 1, 9_000_000)
        fun copy(stage: FileStage, at: Long, friend: String = "f1", song: CardSong = lantern) = IncomingFile("Zm9vYmFyYmF6cXV4MTIzNA", friend, song, file, stage, at = at)
        assertNull(copyState(friend("f1", "Wren"), lantern, emptyList(), emptyList()), "a KJB before 4.2 cannot answer")
        assertEquals(CopyState.Offer, copyState(wren, lantern, emptyList(), emptyList()))
        assertEquals(CopyState.Asked, copyState(wren, lantern, listOf(Want("f1", lantern, 5)), emptyList()))
        assertEquals(CopyState.NotHere, copyState(wren, lantern, listOf(Want("f1", lantern, 5, notHere = true)), emptyList()))
        assertEquals(CopyState.Declined, copyState(wren, lantern, listOf(Want("f1", lantern, 5, notNow = true)), emptyList()))
        assertEquals(CopyState.Offer, copyState(wren, lantern, listOf(Want("f2", lantern, 5), Want("f1", bell, 5)), listOf(copy(FileStage.WAITING, 6, friend = "f2"), copy(FileStage.WAITING, 6, song = bell))))
        val arriving = copy(FileStage.RECEIVING, 6)
        assertEquals(CopyState.File(arriving), copyState(wren, lantern, emptyList(), listOf(arriving)))
        val expired = copy(FileStage.EXPIRED, 4)
        assertEquals(CopyState.File(expired), copyState(wren, lantern, emptyList(), listOf(expired)))
        assertEquals(CopyState.Asked, copyState(wren, lantern, listOf(Want("f1", lantern, 5)), listOf(expired)))
        assertEquals(CopyState.File(arriving), copyState(wren, lantern, listOf(Want("f1", lantern, 5)), listOf(expired, arriving)))
        assertFalse(CopyState.Asked.offered { true })
        assertFalse(CopyState.Declined.offered { true })
        assertFalse(CopyState.NotHere.offered { true })
        assertFalse(CopyState.File(copy(FileStage.HELD, 6)).offered { true })
        assertTrue(CopyState.File(copy(FileStage.FAILED, 6)).offered { true })
        assertFalse(CopyState.File(arriving).offered { true })
        // One this phone can't play would come the same again.
        for (stage in listOf(FileStage.FAILED, FileStage.EXPIRED, FileStage.NO_ROOM)) {
            assertFalse(CopyState.File(copy(stage, 6)).offered { it != "mp3" }, stage.name)
            assertTrue(CopyState.File(copy(stage, 6)).offered { it == "mp3" }, stage.name)
        }
        assertTrue(CopyState.Offer.offered { false })
    }

    @Test
    fun aCardSaysYouHaveItAllSomeOfItMaybeOrNone() {
        assertEquals(Have.ALL, haveOf(Match.Found(mine), null))
        assertEquals(Have.MAYBE, haveOf(Match.Maybe(mine), null))
        assertEquals(Have.NONE, haveOf(Match.Missing, null))
        assertEquals(Have.SOME, haveOf(Match.Found(mine), 3 to 12))
        assertEquals(Have.ALL, haveOf(Match.Found(mine), 12 to 12))
        assertEquals(Have.NONE, haveOf(Match.Missing, 0 to 12))
        assertEquals(Have.SOME, haveOf(Match.Missing, 1 to 12))
        assertEquals(Have.COMING, haveOf(Match.Missing, null, FileStage.HELD))
        for (stage in listOf(FileStage.WAITING, FileStage.RECEIVING, FileStage.SAVED, FileStage.HELD, FileStage.OTHER_COPY)) assertEquals(Have.COMING, haveOf(Match.Missing, null, stage), stage.name)
        for (stage in listOf(FileStage.FAILED, FileStage.EXPIRED, FileStage.NO_ROOM)) assertEquals(Have.LOST, haveOf(Match.Missing, null, stage), stage.name)
        assertEquals(Have.COMING, haveOf(null, null, FileStage.RECEIVING), "before the library is matched")
        assertEquals(Have.ALL, haveOf(Match.Found(mine), null, FileStage.SAVED))
        assertEquals(Have.MAYBE, haveOf(Match.Maybe(mine), null, FileStage.RECEIVING))
    }

    @Test
    fun aSongSentWithItsFileSaysWhichFriendsGetItWithoutTheFile() {
        assertTrue(withoutFile(friend("f1", "Auk"), sendsFile = true))
        assertFalse(withoutFile(friend("f2", "Ouzel").copy(level = 2), sendsFile = true))
        assertFalse(withoutFile(friend("f1", "Auk"), sendsFile = false), "the switch off, or an album, a playlist or a song too big")
    }

    @Test
    fun aFriendPlaysOnlyWhileTheirNewestNowSaysSo() {
        val wren = friend("f1", "Wren")
        val now = 10_000_000L
        val playing = told(lantern, NowState.PLAYING, now - 20_000, positionMs = 60_000)
        val state = HuddleState(friends = listOf(wren), plays = listOf(FriendPlay("f1", now - 900_000, bell)), live = mapOf("f1" to playing))
        assertEquals(FriendNow(wren, FriendPlay("f1", now - 80_000, lantern), playing = true), friendsNow(state, now).single())
        assertTrue(friendsNow(state, now - 20_000 + 150_000).single().playing)
        assertFalse(friendsNow(state, now - 20_000 + 150_001).single().playing, "two heartbeats missed")
        assertEquals(FriendPlay("f1", now - 900_000, bell), friendsNow(state, now - 20_000 + 150_001).single().play, "then their latest play")
        val ending = state.copy(live = mapOf("f1" to told(lantern, NowState.PLAYING, now - 20_000, positionMs = 150_000)))
        assertTrue(friendsNow(ending, now + 60_000).single().playing)
        assertFalse(friendsNow(ending, now + 60_001).single().playing, "its song ended 30 s ago")
        assertFalse(friendsNow(HuddleState(friends = listOf(wren), plays = listOf(FriendPlay("f1", now - 10_000, lantern))), now).single().playing, "their latest play alone never is")
    }

    @Test
    fun aFriendsCoverComesWithTheirSongWhileItPlaysOrIsPaused() {
        val wren = friend("f1", "Wren")
        val now = 10_000_000L
        val cover = NowCover(byteArrayOf(-1, -40, -1))
        val playing = HuddleState(friends = listOf(wren), live = mapOf("f1" to told(lantern, NowState.PLAYING, now - 20_000).copy(cover = cover)))
        assertSame(cover, friendsNow(playing, now).single().cover)
        assertNull(friendsNow(playing, now - 20_000 + 150_001).single().cover, "two heartbeats missed")
        val paused = playing.copy(live = mapOf("f1" to told(lantern, NowState.PAUSED, now - 60_000).copy(cover = cover)))
        assertSame(cover, friendsNow(paused, now).single().cover)
        assertNull(friendsNow(paused, now - 60_000 + 600_001).single().cover, "paused 10 minutes ago")
        assertNull(friendsNow(playing.copy(live = mapOf("f1" to told(lantern, NowState.STOPPED, now - 1_000).copy(cover = cover))), now).single().cover, "stopped")
    }

    @Test
    fun aPausedFriendIsPausedFor10MinutesAndAStoppedOneLeavesAtOnce() {
        val wren = friend("f1", "Wren")
        val now = 10_000_000L
        val history = FriendPlay("f1", now - 900_000, bell)
        val paused = HuddleState(friends = listOf(wren), plays = listOf(history), live = mapOf("f1" to told(lantern, NowState.PAUSED, now - 60_000, positionMs = 30_000)))
        assertEquals(FriendNow(wren, FriendPlay("f1", now - 90_000, lantern), playing = false, paused = true), friendsNow(paused, now).single())
        assertTrue(friendsNow(paused, now - 60_000 + 600_000).single().paused)
        assertEquals(FriendNow(wren, history, playing = false), friendsNow(paused, now - 60_000 + 600_001).single())
        val stopped = paused.copy(live = mapOf("f1" to told(lantern, NowState.STOPPED, now - 1_000, positionMs = 30_000)))
        assertEquals(FriendNow(wren, history, playing = false), friendsNow(stopped, now).single())
    }
}
