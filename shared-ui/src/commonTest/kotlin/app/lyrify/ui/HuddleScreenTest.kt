package app.lyrify.ui

import app.lyrify.huddle.Card
import app.lyrify.huddle.CardKind
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.Friend
import app.lyrify.huddle.FriendPlay
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.Message
import app.lyrify.huddle.NowState
import app.lyrify.huddle.Received
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn

/** The Huddle tab's state rules, on both phones: the start screen's card, who plays what you play, the name gate, the live dot, plays by day. */
class HuddleScreenTest {
    private val lantern = CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 200_000)
    private val bell = CardSong("Brass Bell", "Kit Calloway", "Harbour Glass", 180_000)
    private val card = Card(CardKind.SONG, listOf(lantern))

    private fun friend(id: String, name: String, lastSentAt: Long? = null, rename: String? = null) =
        Friend(id, name, "out-$id", "in-$id", "ok", "ik", "join-$id", addedAt = 1, rename = rename, lastSentAt = lastSentAt)

    /** A friend's now: [song] in [state] at [positionMs], told [at]. */
    private fun told(song: CardSong, state: NowState, at: Long, positionMs: Long = 0) = Message.Now("n-$at", at, song, state, positionMs)

    @Test
    fun theStartScreenShowsTheNewestCardNotOpenedYetFromAFriendStillHere() {
        val friends = listOf(friend("f1", "Wren"))
        assertNull(newestCard(HuddleState(friends = friends), emptyList()))
        val inbox = listOf(Received("m1", "f1", 5, card, opened = true), Received("m2", "gone", 4, card), Received("m3", "f1", 2, card), Received("m4", "f1", 3, card))
        assertEquals("m4", newestCard(HuddleState(friends = friends), inbox)?.id)
    }

    @Test
    fun thePlayerShowsAFriendPlayingTheSameSongFirstThenOneOnTheSameArtistNeverOneWhoStopped() {
        val now = 10_000_000L
        val other = CardSong("Low Tide", "Odile Marsh", null, 200_000)
        val state = HuddleState(
            friends = listOf(friend("f1", "Wren"), friend("f2", "Juniper"), friend("f3", "Rook"), friend("f4", "Avocet")),
            plays = listOf(FriendPlay("f3", now - 30_000, lantern)),
            live = mapOf(
                "f2" to told(bell, NowState.PLAYING, now - 20_000),
                "f1" to told(lantern, NowState.PLAYING, now - 100_000, positionMs = 20_000),
                "f3" to told(lantern, NowState.STOPPED, now - 10_000),
                "f4" to told(other, NowState.PLAYING, now - 10_000),
                "f5" to told(lantern, NowState.PAUSED, now - 10_000),
            ),
        )
        val on = friendsOn(state.copy(friends = state.friends + friend("f5", "Moss")), now, "Paper Lantern", "Kit Calloway")
        assertEquals(listOf("f1" to true, "f2" to false), on.map { it.friend.friend.id to it.sameSong })
        // Case, accents and spacing aside.
        assertEquals(on, friendsOn(state, now, "paper  lantern", "KIT CALLOWAY"))
        // Without an artist, only the same song with no artist either.
        assertTrue(friendsOn(state, now, "Paper Lantern", null).isEmpty())
        assertEquals(listOf("f4" to false), friendsOn(state, now, "High Tide", "odile marsh").map { it.friend.friend.id to it.sameSong })
    }

    @Test
    fun huddleAsksForYourNameBeforeAnythingElseThenForAnotherOneWhenAFriendSaysItIsTaken() {
        assertEquals(NameGate.NAME, nameGate(HuddleState()))
        assertEquals(NameGate.NAME, nameGate(HuddleState(friends = listOf(friend("f1", "Wren").copy(asksNewName = true)))))
        assertNull(nameGate(HuddleState(name = "Juniper", friends = listOf(friend("f1", "Wren")))))
        assertEquals(NameGate.NEW_NAME, nameGate(HuddleState(name = "Juniper", friends = listOf(friend("f1", "Wren"), friend("f2", "Rook").copy(asksNewName = true)))))
    }

    @Test
    fun theBarsHuddleHasItsLiveDotWhileAFriendStillHerePlaysNow() {
        val now = 10_000_000L
        val wren = friend("f1", "Wren")
        assertFalse(huddleLive(HuddleState(friends = listOf(wren)), now).playing.isNotEmpty())
        assertTrue(huddleLive(HuddleState(friends = listOf(wren), live = mapOf("f1" to told(lantern, NowState.PLAYING, now - 60_000))), now).playing.isNotEmpty())
        assertFalse(huddleLive(HuddleState(friends = listOf(wren), live = mapOf("f1" to told(lantern, NowState.PAUSED, now - 60_000))), now).playing.isNotEmpty(), "paused")
        assertFalse(huddleLive(HuddleState(friends = listOf(wren), plays = listOf(FriendPlay("f1", now - 60_000, lantern))), now).playing.isNotEmpty(), "a play alone")
        assertFalse(huddleLive(HuddleState(live = mapOf("f1" to told(lantern, NowState.PLAYING, now - 60_000))), now).playing.isNotEmpty())
    }

    @Test
    fun theHeadersHuddleKnowsWhetherANameIsPickedAndWhoPlaysNowByTheNamesYouSeeTheLatestFirst() {
        val now = 10_000_000L
        assertEquals(HuddleLive(joined = false), huddleLive(HuddleState(), now))
        assertEquals(HuddleLive(), huddleLive(HuddleState(standIn = true), now), "not read yet")
        val wren = friend("f1", "Wren", rename = "Wrennie")
        val state = HuddleState(
            name = "Kea",
            friends = listOf(wren, friend("f2", "Juniper"), friend("f3", "Rook")),
            live = mapOf(
                "f1" to told(lantern, NowState.PLAYING, now - 60_000),
                "f2" to told(bell, NowState.PLAYING, now - 30_000),
                "f3" to told(bell, NowState.PLAYING, now - 900_000),
            ),
        )
        assertEquals(HuddleLive(joined = true, playing = listOf("Juniper", "Wrennie")), huddleLive(state, now))
        assertEquals(HuddleLive(joined = true), huddleLive(state, now + 900_000))
        // A now from someone no longer a friend counts for nothing.
        assertEquals(HuddleLive(joined = true), huddleLive(HuddleState(name = "Kea", live = mapOf("f9" to told(lantern, NowState.PLAYING, now - 60_000))), now))
    }

    @Test
    fun aFriendsPlaysReadByDayTheNewestDayFirstEachPlayOnTheDayThePhonesClockSays() {
        val zone = TimeZone.of("+03:00")
        val midnight = LocalDate(2026, 11, 23).atStartOfDayIn(zone).toEpochMilliseconds()
        val plays = listOf(
            FriendPlay("f1", midnight + 60_000, lantern),
            FriendPlay("f1", midnight, bell),
            FriendPlay("f1", midnight - 1, lantern),
            // A day without plays has no heading.
            FriendPlay("f1", midnight - 2 * 86_400_000L - 1, bell),
        )
        assertEquals(
            listOf(
                LocalDate(2026, 11, 23) to plays.take(2),
                LocalDate(2026, 11, 22) to listOf(plays[2]),
                LocalDate(2026, 11, 20) to listOf(plays[3]),
            ),
            playDays(plays, zone),
        )
        assertEquals(LocalDate(2026, 11, 22), playDays(plays.take(1), TimeZone.UTC).single().first, "another zone, another day")
        assertTrue(playDays(emptyList(), zone).isEmpty())
    }
}
