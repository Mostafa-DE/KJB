package app.lyrify.huddle

import app.lyrify.books.BookMarks
import app.lyrify.data.LyricsStatus
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.song
import app.lyrify.player.CoverFound
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.Settings
import app.lyrify.suggestions.FriendPlay as SuggestionsPlay
import app.lyrify.ui.picture
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom

/**
 * Huddle between made-up phones on one fake server: invites, cards there and back once, Undo, offline, plays shared
 * only by the rules (per friend, Listen privately, a day at most), what a friend's player does now, removing a friend,
 * and how often KJB asks.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HuddleTest {
    private val server = FakeServer()
    private val host = "kjb-huddle.up.railway.app"
    private val hosts = listOf(host, "huddle.example.org")
    private var now = 1_700_000_000_000L
    private val random = SecureRandom()
    private val song = Card(CardKind.SONG, listOf(lantern), note = "for the drive")

    /** Each phone's history, closed after the test. */
    private val histories = ArrayList<JdbcHuddleLog>()

    @After
    fun close() = histories.forEach(JdbcHuddleLog::close)

    private fun history(): JdbcHuddleLog = JdbcHuddleLog().also(histories::add)

    /** A phone whose clock is [ahead] of the server's. */
    private fun TestScope.phone(
        name: String? = null,
        storage: MemoryHuddle = MemoryHuddle(HuddleState(name = name)),
        ahead: Long = 0,
        history: JdbcHuddleLog = history(),
        log: (String) -> Unit = {},
        openCamp: () -> String? = { null },
        decode: (ByteArray) -> Message? = Messages::decode,
        countsPlays: Boolean = true,
    ): Pair<Huddle, MemoryHuddle> {
        server.clock = { now + testScheduler.currentTime }
        return Huddle(storage, server, host, hosts, { now + ahead + testScheduler.currentTime }, random, backgroundScope, history, log, openCamp = openCamp, photos = tempPhotos(), opens = { it.picture != null }, decode = decode, countsPlays = countsPlays) to storage
    }

    /** The cards friends sent [this] phone, the newest first, as Sent to you's See all lists them. */
    private suspend fun Huddle.cards(): List<Received> = received(0, 100)!!

    /** Made-up friends [ids] as huddle.json holds them: Suggestions read the plays of friends still here. */
    private fun friendsOf(vararg ids: String): List<Friend> = ids.map { Friend(it, "Friend $it", "out-$it", "in-$it", "ok", "ik", "join-$it", addedAt = 0) }

    /** [huddle]'s new invite link with [card]. */
    private suspend fun link(huddle: Huddle, card: Card? = null): String = (huddle.invite(card) as Invited.Link).text

    /** A Camp member's phone named [name], who knows who it is ([HuddleState.self]), as every member reads it. */
    private fun TestScope.member(name: String): Pair<Huddle, MemoryHuddle> = phone(storage = MemoryHuddle(HuddleState(name = name, self = name.padEnd(22, '0'))))

    /** [huddle]'s friend request in the Camp [campId] for the member [forSelf] (F2): its link. */
    private suspend fun request(huddle: Huddle, forSelf: String, campId: String = "camp-1"): String = (huddle.invite(null, forSelf, campId) as Invited.Link).text

    /**
     * A now in [state] from a friend's KJB before 4.3, which tells neither when its playing began nor when it last stopped,
     * to the friend [to] (their record on the sender's phone), as the server got it at the test's time.
     */
    private fun nowFromOlderKjb(to: Friend, state: NowState, song: CardSong, positionMs: Long) {
        val now = Messages.encode(Message.Now("older-${System.nanoTime()}", 0, song, state, positionMs))
        server.replay(to.outBox, HuddleCrypto.encode(HuddleCrypto.seal(HuddleCrypto.decode(to.outKey)!!, now, to.outBox.encodeToByteArray(), random)))
    }

    /** Wren invites Juniper with [card], Juniper accepts, Wren's KJB sees the join: both are friends. */
    private suspend fun friends(wren: Huddle, juniper: Huddle, card: Card? = null): Pair<Friend, Friend> {
        val link = link(wren, card)
        val accepted = juniper.accept(checkNotNull(juniper.parse(link))) as Accepted.Joined
        assertTrue(wren.sync())
        return wren.state.first().friends.single() to accepted.friend
    }

    @Test
    fun `an invite accepted on the other phone makes both friends, with each other's names and the first song`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val link = link(wren, song)
        assertTrue(link.startsWith("https://$host/i#"))
        assertEquals(1, wrenState.now.invites.size)
        assertEquals("the invite waits on the server under its owner id", wrenState.now.invites.single().owner, server.invites.values.single().first)
        val invite = juniper.parse(link)!!
        assertEquals("Wren", invite.name)
        val accepted = juniper.accept(invite) as Accepted.Joined
        assertEquals("Wren", accepted.friend.name)
        // The first song is there the moment KJB opens the link, from Wren.
        assertEquals(listOf(song), juniper.cards().map { it.card })
        assertEquals(accepted.friend.id, juniper.cards().single().friend)

        assertTrue(wren.sync())
        val juniperOnWren = wrenState.now.friends.single()
        assertEquals("Juniper", juniperOnWren.name)
        assertTrue(wrenState.now.invites.isEmpty())
        assertTrue("the invite is deleted once read", server.invites.isEmpty())
        assertEquals(juniperOnWren.outBox, accepted.friend.inBox)
        assertEquals(juniperOnWren.inBox, accepted.friend.outBox)
    }

    @Test
    fun `a card too long for the link goes once the friend joins`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val album = Card(CardKind.ALBUM, (1..40).map { lantern.copy(title = "Track $it") }, name = "Harbour Glass")
        val invite = juniper.parse(link(wren, album))!!
        assertNull(invite.card)
        juniper.accept(invite)
        wren.sync()
        advanceTimeBy(Huddle.UNDO_MS + 1)
        juniper.sync()
        assertEquals(listOf(album), juniper.cards().map { it.card })
    }

    @Test
    fun `a card sent arrives once, from the right friend, and leaves the server`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        val card = Card(CardKind.PLAYLIST, listOf(lantern, bell), name = "Sunday", note = "try these")
        assertNotNull(wren.send(juniperOnWren.id, card))
        advanceTimeBy(Huddle.UNDO_MS + 1)
        assertEquals(1, server.waiting(juniperOnWren.outBox).size)
        assertEquals(Kind.CARD, server.kinds.values.last())

        assertTrue(juniper.sync())
        val received = juniper.cards().first()
        assertEquals(card, received.card)
        assertEquals(wrenOnJuniper.id, received.friend)
        assertFalse(received.opened)
        assertTrue("acknowledged", server.waiting(juniperOnWren.outBox).isEmpty())
        juniper.sync()
        assertEquals(1, juniper.cards().count { it.card == card })
    }

    @Test
    fun `a card a friend sends, or the song an invite brings, says not played till a play of it counts, and the lists read again then`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, _) = friends(wren, juniper, song)
        val brought = juniper.cards().single()
        assertFalse(brought.played)
        assertNotNull(wren.send(juniperOnWren.id, Card(CardKind.SONG, listOf(bell))))
        advanceTimeBy(Huddle.UNDO_MS + 1)
        assertTrue(juniper.sync())
        val sent = juniper.cards().first { it.id != brought.id }
        // Both came at the same moment here: their order is HuddleStoreTest's.
        assertEquals(setOf(sent.id, brought.id), juniper.unplayed().map { it.id }.toSet())
        val written = juniper.cardsWritten.value
        assertTrue(juniper.cardsPlayed(listOf(brought.id)))
        assertEquals(written + 1, juniper.cardsWritten.value)
        assertEquals(listOf(sent.id), juniper.unplayed().map { it.id })
        assertTrue(juniper.cards().single { it.id == brought.id }.played)
    }

    @Test
    fun `a phone that counts no plays has every friend's card as played, a sent one's and an invite's`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper", countsPlays = false)
        val (juniperOnWren, _) = friends(wren, juniper, song)
        assertNotNull(wren.send(juniperOnWren.id, Card(CardKind.SONG, listOf(bell))))
        advanceTimeBy(Huddle.UNDO_MS + 1)
        assertTrue(juniper.sync())
        assertEquals(listOf(true, true), juniper.cards().map { it.played })
        assertEquals(emptyList<Received>(), juniper.unplayed())
    }

    @Test
    fun `Undo before the card goes leaves nothing on the server`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, _) = friends(wren, juniper)
        val id = wren.send(juniperOnWren.id, song)!!
        assertTrue(wren.unsend(id))
        advanceTimeBy(Huddle.UNDO_MS + 1)
        wren.flush()
        assertTrue(server.waiting(juniperOnWren.outBox).isEmpty())
        assertTrue(wrenState.now.outbox.isEmpty())
        assertFalse("too late once it went", wren.unsend(id))
    }

    @Test
    fun `a card told to go now goes before its hold is over, once, and no other does`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, _) = friends(wren, juniper)
        val id = wren.send(juniperOnWren.id, song)!!
        val other = wren.send(juniperOnWren.id, song)!!
        server.online = false
        assertFalse(wren.sendNow(id))
        server.online = true
        assertTrue(wren.sendNow(id))
        assertEquals(listOf(other), wrenState.now.outbox.map { it.id })
        assertEquals(1, server.waiting(juniperOnWren.outBox).size)
        assertTrue("gone already", wren.sendNow(id))
        advanceTimeBy(Huddle.UNDO_MS + 1)
        assertEquals(2, server.waiting(juniperOnWren.outBox).size)
    }

    @Test
    fun `a card sent without network waits on the phone and goes at the next sync`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, _) = friends(wren, juniper)
        server.online = false
        wren.send(juniperOnWren.id, song)
        advanceTimeBy(Huddle.UNDO_MS + 1)
        assertEquals(1, wrenState.now.outbox.size)
        server.online = true
        assertTrue(wren.sync())
        assertTrue(wrenState.now.outbox.isEmpty())
        assertEquals(1, server.waiting(juniperOnWren.outBox).size)
    }

    @Test
    fun `the play log's write the cards not played yet were last read to is kept, so the next start reads only the plays written after it`() = runTest {
        val (juniper, storage) = phone("Juniper")
        assertNull(juniper.state.first().playsRead)
        assertTrue(juniper.playsRead(9_000))
        assertEquals(9_000L, phone(storage = storage).first.state.first().playsRead)
    }

    @Test
    fun `a copy the server sends again, or a card sent back to its sender, is dropped`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, _) = friends(wren, juniper)
        wren.send(juniperOnWren.id, song)
        advanceTimeBy(Huddle.UNDO_MS + 1)
        val data = server.waiting(juniperOnWren.outBox).single().data
        juniper.sync()
        server.replay(juniperOnWren.outBox, data)
        juniper.sync()
        assertEquals(1, juniper.cards().size)
        assertTrue("the replay is acknowledged too", server.waiting(juniperOnWren.outBox).isEmpty())
        // The server hands Wren's own card back to Wren: it was sealed for the other way, so it never opens.
        server.replay(juniperOnWren.inBox, data)
        wren.sync()
        assertTrue(wren.cards().isEmpty())
    }

    @Test
    fun `an invite someone used first says so, your own is told apart, and a second tap is not a second friend`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, juniperState) = phone("Juniper")
        val (rook, rookState) = phone("Rook")
        val link = link(wren)
        assertTrue(juniper.accept(juniper.parse(link)!!) is Accepted.Joined)
        assertEquals(Accepted.Taken, rook.accept(rook.parse(link)!!))
        assertTrue(rookState.now.friends.isEmpty())
        assertEquals(Accepted.Own, wren.accept(wren.parse(link)!!))
        assertTrue(juniper.accept(juniper.parse(link)!!) is Accepted.Already)
        assertEquals(1, juniperState.now.friends.size)
    }

    @Test
    fun `a new invite from a friend is known by who made it, not by name - the sheet says so, nobody joins, and the link stays for someone else`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, juniperState) = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        assertNotNull(wrenState.now.self)
        assertEquals("each phone knows who the other is", wrenState.now.self, juniperState.now.friends.single().self)
        assertEquals(juniperState.now.self, wrenState.now.friends.single().self)
        // Wren renamed and a new invite: still Wren (user 2026-11-25: by who, never by name).
        assertTrue(wren.setName("Wren Vale"))
        val invite = checkNotNull(juniper.parse(link(wren)))
        assertEquals(wrenOnJuniper.id, juniperState.now.friendBy(invite)?.id)
        assertEquals(wrenOnJuniper.id, (juniper.accept(invite) as Accepted.Already).friend.id)
        assertEquals(1, juniperState.now.friends.size)
        assertEquals("the invite waits for someone else", 1, server.invites.size)
        assertTrue(wren.sync())
        assertEquals(1, wrenState.now.friends.size)
        assertEquals(1, wrenState.now.invites.size)
        // The other way round too.
        assertEquals(juniperOnWren.id, (wren.accept(checkNotNull(wren.parse(link(juniper)))) as Accepted.Already).friend.id)
        // Someone else who goes by the same name is someone else.
        val (other, _) = phone("Wren Vale")
        val stranger = checkNotNull(juniper.parse(link(other)))
        assertNull(juniperState.now.friendBy(stranger))
        assertTrue(juniper.accept(stranger) is Accepted.Joined)
        assertEquals(2, juniperState.now.friends.size)
    }

    @Test
    fun `friends from before tell each other who they are at the next sync, and a join that crossed it leaves one friend on each phone, quietly`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, juniperState) = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        // As KJB 4.0 kept them: nobody knows who anybody is.
        listOf(wrenState, juniperState).forEach { phone -> phone.change { state -> state.copy(self = null, friends = state.friends.map { it.copy(self = null) }) } }
        // Wren's KJB tells Juniper at its next sync; before Juniper's KJB reads it, Juniper joins Wren's new invite.
        assertTrue(wren.sync())
        assertNotNull(wrenState.now.self)
        assertTrue(juniper.accept(checkNotNull(juniper.parse(link(wren, song)))) is Accepted.Joined)
        assertEquals(2, juniperState.now.friends.size)
        assertTrue(wren.sync())
        assertTrue(juniper.sync())
        assertTrue(wren.sync())
        // The card the second invite brought went with that friend: nothing kept under nobody (Grok review).
        assertTrue(juniper.cards().isEmpty())
        assertTrue(juniperState.now.inbox.isEmpty())
        // Each phone keeps the friend it had, with the history, and lets the newer one go: no past friend, no "Wren 2".
        assertEquals(listOf(juniperOnWren.id), wrenState.now.friends.map { it.id })
        assertEquals(listOf(wrenOnJuniper.id), juniperState.now.friends.map { it.id })
        assertTrue(wrenState.now.past.isEmpty())
        assertTrue(juniperState.now.past.isEmpty())
        assertEquals("only Juniper's first join is greeted", listOf(juniperOnWren.id), wrenState.now.joined)
        assertEquals(wrenState.now.self, juniperState.now.friends.single().self)
        assertEquals(juniperState.now.self, wrenState.now.friends.single().self)
        assertTrue(juniper.accept(checkNotNull(juniper.parse(link(wren)))) is Accepted.Already)
    }

    @Test
    fun `a friend whose older KJB read your id and let it go learns it once they update`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, juniperState) = phone("Juniper")
        val (juniperOnWren, _) = friends(wren, juniper)
        listOf(wrenState, juniperState).forEach { phone -> phone.change { state -> state.copy(self = null, friends = state.friends.map { it.copy(self = null) }) } }
        // Wren updates first and tells Juniper, whose KJB 4.0 reads the profile without the id and acknowledges it.
        assertTrue(wren.sync())
        val told = server.waiting(juniperOnWren.outBox)
        assertEquals(1, told.size)
        assertTrue(server.ack(mapOf(juniperOnWren.outBox to told.single().seq)))
        // Juniper updates: their id goes to Wren, and Wren's answer tells them Wren's (Grok review).
        assertTrue(juniper.sync())
        assertTrue(wren.sync())
        assertTrue(juniper.sync())
        assertEquals(wrenState.now.self, juniperState.now.friends.single().self)
        assertEquals(juniperState.now.self, wrenState.now.friends.single().self)
        assertTrue(juniper.accept(checkNotNull(juniper.parse(link(wren)))) is Accepted.Already)
    }

    @Test
    fun `a friend's profile never changes who another friend is, so no friend can make you drop one of long standing`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, juniperState) = phone("Juniper")
        val (rook, rookState) = phone("Rook")
        assertTrue(rook.accept(checkNotNull(rook.parse(link(wren)))) is Accepted.Joined)
        assertTrue(juniper.accept(checkNotNull(juniper.parse(link(wren)))) is Accepted.Joined)
        assertTrue(wren.sync())
        assertEquals(2, wrenState.now.friends.size)
        val rookId = wrenState.now.friends.first().id
        val juniperSelf = checkNotNull(juniperState.now.self)
        // Rook's KJB, changed, says Rook is Juniper.
        var lies = 0
        suspend fun lie() {
            val toWren = rookState.now.friends.single()
            val sealed = HuddleCrypto.seal(HuddleCrypto.decode(toWren.outKey)!!, Messages.encode(Message.Profile("lie-${++lies}", now, "Rook", self = juniperSelf)), toWren.outBox.encodeToByteArray(), random)
            server.send(toWren.outBox, Kind.PROFILE, HuddleCrypto.encode(sealed))
        }
        lie()
        assertTrue(wren.sync())
        assertEquals("who Rook is, once known, stays", rookState.now.self, wrenState.now.friends.first { it.id == rookId }.self)
        assertEquals(2, wrenState.now.friends.size)
        // A friend from before whose id Wren never learned says so: Juniper, a friend for more than a week, stays.
        wrenState.change { state -> state.copy(friends = state.friends.map { if (it.id == rookId) it.copy(self = null) else it.copy(addedAt = it.addedAt - 8 * 24 * Huddle.HOUR_MS) }) }
        lie()
        assertTrue(wren.sync())
        assertEquals(2, wrenState.now.friends.size)
    }

    @Test
    fun `a friend's join of your new invite, before their KJB knew it was yours, adds nobody and uses the invite up`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, juniperState) = phone("Juniper")
        val (juniperOnWren, _) = friends(wren, juniper)
        juniperState.change { state -> state.copy(friends = state.friends.map { it.copy(self = null) }) }
        assertTrue(juniper.accept(checkNotNull(juniper.parse(link(wren)))) is Accepted.Joined)
        assertTrue(wren.sync())
        assertEquals(listOf(juniperOnWren.id), wrenState.now.friends.map { it.id })
        assertTrue(wrenState.now.invites.isEmpty())
        assertTrue("the slot is deleted once read", server.invites.isEmpty())
        assertEquals("no second \"joined your Huddle\"", listOf(juniperOnWren.id), wrenState.now.joined)
    }

    @Test
    fun `without a name nothing is invited or accepted, and without network nothing is half made`() = runTest {
        val (wren, wrenState) = phone()
        val (juniper, juniperState) = phone()
        assertEquals(Invited.NoName, wren.invite(song))
        assertTrue(wren.setName("  Wren "))
        assertEquals("Wren", wrenState.now.name)
        assertFalse(wren.setName("   "))
        server.online = false
        assertEquals(Invited.NoAnswer, wren.invite(song))
        assertTrue("no invite the server never heard of", wrenState.now.invites.isEmpty())
        server.online = true
        val invite = juniper.parse(link(wren, song))!!
        assertEquals(Accepted.NoName, juniper.accept(invite))
        juniper.setName("Juniper")
        server.online = false
        assertEquals(Accepted.NoAnswer, juniper.accept(invite))
        assertTrue(juniperState.now.friends.isEmpty())
        assertTrue(juniper.cards().isEmpty())
        server.online = true
        assertTrue(juniper.accept(invite) is Accepted.Joined)
    }

    @Test
    fun `sharing plays is on for both phones from the join, and a friend you stop sharing with gets nothing`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        assertTrue("the inviter shares", juniperOnWren.sharePlays)
        assertTrue("the friend who joined shares", wrenOnJuniper.sharePlays)
        juniper.played(bell, now - 1, favourite = true)
        assertEquals(1, server.waiting(wrenOnJuniper.outBox).size)
        assertEquals(Kind.PLAY, server.kinds.values.last())
        wren.sync()
        assertEquals(listOf(FriendPlay(juniperOnWren.id, now - 1, bell, favourite = true)), wrenState.now.plays)
        assertTrue("a play is gone from the server once acknowledged", server.waiting(wrenOnJuniper.outBox).isEmpty())

        assertTrue(juniper.sharePlays(wrenOnJuniper.id, false))
        juniper.played(lantern, now)
        assertTrue(server.waiting(wrenOnJuniper.outBox).isEmpty())
    }

    @Test
    fun `one ticket is one invite, however often its link is shared or copied, and another ticket is another`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val first = wren.ticketLink("ticket-1", song) as Invited.Link
        assertEquals(first, wren.ticketLink("ticket-1", song))
        assertEquals(1, wrenState.now.invites.size)
        assertEquals(1, server.invites.size)
        val other = wren.ticketLink("ticket-2", null) as Invited.Link
        assertTrue(other != first)
        assertEquals(2, server.invites.size)
    }

    @Test
    fun `the same link joined twice at once, a turn of the phone mid-join, makes one friend`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, juniperState) = phone("Juniper")
        val invite = checkNotNull(juniper.parse(link(wren)))
        server.acceptDelay = 1_000
        val one = async { juniper.accept(invite) }
        val two = async { juniper.accept(invite) }
        val answers = listOf(one.await(), two.await())
        assertEquals(1, juniperState.now.friends.size)
        assertEquals(1, answers.count { it is Accepted.Joined })
        assertEquals(1, answers.count { it is Accepted.Already })
    }

    @Test
    fun `a play without an answer is sent again after 30 s, 2 min and 10 min from the player, with KJB not in front`() = runTest {
        val logged = ArrayList<String>()
        val (wren, _) = phone("Wren")
        val (juniper, juniperState) = phone("Juniper", log = { logged += it })
        val (_, wrenOnJuniper) = friends(wren, juniper)
        server.online = false
        val sends = server.requests.count { it == "send" }
        // No syncWhileInFront here: the screen is off, the music plays.
        juniper.played(bell, now)
        assertEquals(sends + 1, server.requests.count { it == "send" })
        advanceTimeBy(30_000)
        runCurrent()
        assertEquals(sends + 2, server.requests.count { it == "send" })
        assertTrue(logged.toString(), "huddle: play not sent, next try in 30 s" in logged)
        advanceTimeBy(2 * 60_000L)
        runCurrent()
        assertEquals(sends + 3, server.requests.count { it == "send" })
        server.online = true
        advanceTimeBy(10 * 60_000L - 1)
        runCurrent()
        assertTrue(server.waiting(wrenOnJuniper.outBox).isEmpty())
        advanceTimeBy(1)
        runCurrent()
        assertEquals(1, server.waiting(wrenOnJuniper.outBox).size)
        assertTrue(juniperState.now.outbox.isEmpty())
        advanceTimeBy(Huddle.HOUR_MS)
        runCurrent()
        assertEquals("sent once, then no more tries", sends + 4, server.requests.count { it == "send" })
    }

    @Test
    fun `a newcomer named as a friend you have shows under a stand-in name and is asked for another, until they pick one`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (other, otherState) = phone("Juniper")
        val (juniperOnWren, _) = friends(wren, juniper)
        val accepted = other.accept(checkNotNull(other.parse(link(wren)))) as Accepted.Joined
        assertTrue(wren.sync())
        val newcomer = wrenState.now.friends.single { it.id != juniperOnWren.id }
        assertEquals("the name they gave is kept", "Juniper", newcomer.name)
        assertEquals("Juniper 2", newcomer.taken)
        assertEquals("Juniper 2", newcomer.shownName)
        assertEquals("the friend from before is left as they were", juniperOnWren, wrenState.now.friends.single { it.id == juniperOnWren.id })
        assertEquals(Kind.PROFILE, server.kinds.values.last())

        // The newcomer's KJB hears it, and asks them for another name.
        assertTrue(other.sync())
        val wrenOnOther = otherState.now.friends.single()
        assertTrue(wrenOnOther.asksNewName)
        assertEquals(accepted.friend.id, wrenOnOther.id)
        assertEquals("Wren", wrenOnOther.name)

        // Another name that is taken too (case aside) keeps the stand-in, and asks again.
        assertTrue(other.setName("JUNIPER"))
        assertFalse(otherState.now.friends.single().asksNewName)
        wren.sync()
        assertEquals("Juniper 2", wrenState.now.friends.single { it.id == newcomer.id }.shownName)
        other.sync()
        assertTrue(otherState.now.friends.single().asksNewName)

        // A free one is shown as it is, and nobody asks any more.
        assertTrue(other.setName("Juniper Vale"))
        wren.sync()
        val renamed = wrenState.now.friends.single { it.id == newcomer.id }
        assertEquals("Juniper Vale", renamed.name)
        assertNull(renamed.taken)
        assertEquals("Juniper Vale", renamed.shownName)
        other.sync()
        assertFalse(otherState.now.friends.single().asksNewName)
    }

    @Test
    fun `an inviter named as a friend the joiner has is the newcomer on the joiner's phone, and is asked for another`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (rook, rookState) = phone("Rook")
        val (other, _) = phone("wren")
        friends(wren, rook)
        val joined = rook.accept(checkNotNull(rook.parse(link(other)))) as Accepted.Joined
        assertEquals("wren 2", joined.friend.shownName)
        assertEquals(listOf("Wren", "wren 2"), rookState.now.friends.map { it.shownName })
        runCurrent()
        other.sync()
        assertTrue(other.state.first().friends.single().asksNewName)
        assertFalse(wrenState.now.friends.single().asksNewName)
    }

    @Test
    fun `a newcomer who changes to another friend's name shows under a stand-in of that name, and is asked again`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (rook, _) = phone("Rook")
        val (other, otherState) = phone("Juniper")
        friends(wren, juniper)
        rook.accept(checkNotNull(rook.parse(link(wren))))
        other.accept(checkNotNull(other.parse(link(wren))))
        wren.sync()
        val newcomer = wrenState.now.friends.single { it.taken != null }
        assertEquals("Juniper 2", newcomer.shownName)
        other.sync()
        assertTrue(other.setName("rook"))
        wren.sync()
        assertEquals("rook 2", wrenState.now.friends.single { it.id == newcomer.id }.shownName)
        other.sync()
        assertTrue(otherState.now.friends.single().asksNewName)
    }

    @Test
    fun `a stand-in under a name you gave the friend stays taken, so the next newcomer gets another`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (second, _) = phone("Juniper")
        val (third, _) = phone("Juniper")
        friends(wren, juniper)
        second.accept(checkNotNull(second.parse(link(wren))))
        wren.sync()
        val renamed = wrenState.now.friends.single { it.taken != null }
        assertTrue(wren.rename(renamed.id, "Junco"))
        third.accept(checkNotNull(third.parse(link(wren))))
        wren.sync()
        assertEquals("Juniper 3", wrenState.now.friends.single { it.id != renamed.id && it.taken != null }.taken)
        // Your name for them taken back: every friend shows a name of their own.
        assertTrue(wren.rename(renamed.id, null))
        assertEquals(3, wrenState.now.friends.map { it.shownName.lowercase() }.distinct().size)
    }

    @Test
    fun `a join written on a second try, after the friend of the same name left, gets no stand-in and asks nothing`() = runTest {
        val (wren, _) = phone("Wren")
        val (other, otherState) = phone("wren")
        val rookState = MemoryHuddle(HuddleState(name = "Rook"))
        // The friend who leaves while the first write of a new friend fails (a full disk): the change runs again.
        var leaves: String? = null
        val storage = object : HuddleStorage {
            override val state = rookState.state

            override suspend fun change(change: (HuddleState) -> HuddleState): Boolean {
                val gone = leaves
                if (gone != null && change(rookState.now).friends.size > rookState.now.friends.size) {
                    leaves = null
                    rookState.change { state -> state.copy(friends = state.friends.filterNot { it.id == gone }) }
                }
                return rookState.change(change)
            }
        }
        val rook = Huddle(storage, server, host, hosts, { now + testScheduler.currentTime }, random, backgroundScope, history(), photos = tempPhotos(), opens = { it.picture != null })
        leaves = friends(wren, rook).second.id
        val joined = rook.accept(checkNotNull(rook.parse(link(other)))) as Accepted.Joined
        assertNull(joined.friend.taken)
        assertEquals(listOf("wren"), rookState.now.friends.map { it.shownName })
        runCurrent()
        other.sync()
        assertFalse(otherState.now.friends.single().asksNewName)
    }

    @Test
    fun `your new name reaches every friend, and a name you gave a friend still wins on your phone`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, juniperState) = phone("Juniper")
        val (rook, rookState) = phone("Rook")
        val (_, wrenOnJuniper) = friends(wren, juniper)
        rook.accept(checkNotNull(rook.parse(link(wren))))
        wren.sync()
        assertTrue(wren.setName("  Wren   Calloway "))
        juniper.sync()
        rook.sync()
        assertEquals("Wren Calloway", juniperState.now.friends.single().name)
        assertEquals("Wren Calloway", rookState.now.friends.single().name)
        juniper.rename(wrenOnJuniper.id, "W")
        assertTrue(wren.setName("Wren"))
        juniper.sync()
        assertEquals("Wren", juniperState.now.friends.single().name)
        assertEquals("W", juniperState.now.friends.single().shownName)
        // The same name again, or none, changes and sends nothing.
        val sends = server.requests.count { it == "send" }
        assertTrue(wren.setName("Wren"))
        assertFalse(wren.setName("  ‎ "))
        assertEquals(sends, server.requests.count { it == "send" })
    }

    @Test
    fun `a friend who joined your invite is celebrated once, on the inviter's phone only`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, juniperState) = phone("Juniper")
        val (juniperOnWren, _) = friends(wren, juniper)
        assertEquals(listOf(juniperOnWren.id), wrenState.now.joined)
        assertTrue(juniperState.now.joined.isEmpty())
        assertTrue(wren.celebrated(juniperOnWren.id))
        assertTrue(wrenState.now.joined.isEmpty())
        // Removed before it was shown: nothing is left to show.
        val (rook, _) = phone("Rook")
        rook.accept(checkNotNull(rook.parse(link(wren))))
        wren.sync()
        val rookOnWren = wrenState.now.friends.single { it.name == "Rook" }
        assertEquals(listOf(rookOnWren.id), wrenState.now.joined)
        wren.remove(rookOnWren.id)
        assertTrue(wrenState.now.joined.isEmpty())
    }

    @Test
    fun `Listen privately shares nothing until its time is up, or until it is turned off`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (_, wrenOnJuniper) = friends(wren, juniper)
        juniper.sharePlays(wrenOnJuniper.id, true)
        assertTrue(juniper.listenPrivately(now + Huddle.HOUR_MS))
        juniper.played(bell, now)
        assertTrue(server.waiting(wrenOnJuniper.outBox).isEmpty())
        advanceTimeBy(Huddle.HOUR_MS)
        juniper.played(bell, now + Huddle.HOUR_MS)
        assertEquals(1, server.waiting(wrenOnJuniper.outBox).size)

        juniper.listenPrivately(HuddleState.FOREVER)
        advanceTimeBy(100 * Huddle.HOUR_MS)
        juniper.played(lantern, now + 101 * Huddle.HOUR_MS)
        assertEquals(1, server.waiting(wrenOnJuniper.outBox).size)
        juniper.listenPrivately(null)
        juniper.played(lantern, now + 101 * Huddle.HOUR_MS)
        assertEquals(2, server.waiting(wrenOnJuniper.outBox).size)
    }

    @Test
    fun `a play that could not go within a day is dropped, never sent late`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, juniperState) = phone("Juniper")
        val (_, wrenOnJuniper) = friends(wren, juniper)
        juniper.sharePlays(wrenOnJuniper.id, true)
        server.online = false
        juniper.played(bell, now)
        assertEquals(1, juniperState.now.outbox.size)
        advanceTimeBy(24 * Huddle.HOUR_MS + 1)
        server.online = true
        juniper.sync()
        assertTrue(juniperState.now.outbox.isEmpty())
        assertTrue(server.waiting(wrenOnJuniper.outBox).isEmpty())
    }

    @Test
    fun `removing a friend tells them, the friendship goes from both phones and the server, and each keeps the history as a past friend`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, juniperState) = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        wren.send(juniperOnWren.id, song)
        wren.played(bell, now + testScheduler.currentTime)
        juniper.played(lantern, now + testScheduler.currentTime)
        advanceTimeBy(Huddle.UNDO_MS + 1)
        juniper.sync()
        wren.sync()
        assertEquals(1, juniper.friendPlays(wrenOnJuniper.id, 0, 10).size)
        assertEquals(1, wren.friendPlays(juniperOnWren.id, 0, 10).size)
        assertTrue(wren.remove(juniperOnWren.id))
        assertTrue(wrenState.now.friends.isEmpty())
        assertFalse(juniperOnWren.inBox in server.boxes)
        // Changed on purpose (user 2026-11-23, item 59): what went between you stays, under the name you saw them by.
        assertEquals(listOf(juniperOnWren.id to "Juniper"), wrenState.now.past.map { it.id to it.name })
        assertEquals("what went between you stays", listOf(song), wren.thread(juniperOnWren.id, 0, 10).map { it.card })
        assertEquals(listOf(lantern), wren.friendPlays(juniperOnWren.id, 0, 10).map { it.song })
        juniper.sync()
        assertTrue(juniperState.now.friends.isEmpty())
        assertEquals("their goodbye: a past friend on their phone too", listOf(wrenOnJuniper.id to "Wren"), juniperState.now.past.map { it.id to it.name })
        assertEquals("their cards stay", listOf(song), juniper.cards().map { it.card })
        assertEquals("and their plays", listOf(bell), juniper.friendPlays(wrenOnJuniper.id, 0, 10).map { it.song })
        assertTrue(server.boxes.values.all { it.isEmpty() })
        assertTrue("nothing waits to go to them", wrenState.now.outbox.isEmpty() && juniperState.now.outbox.isEmpty())
    }

    @Test
    fun `a goodbye keeps the history under the name you saw them by, drops what came after it unkept, and their mailbox is never read again`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper, song)
        assertTrue(wren.rename(juniperOnWren.id, "Junco"))
        juniper.played(lantern, now + testScheduler.currentTime)
        // Later than the invite's card, so the thread's order is known.
        advanceTimeBy(1_000)
        juniper.send(wrenOnJuniper.id, Card(CardKind.SONG, listOf(bell), note = "one more"))
        advanceTimeBy(Huddle.UNDO_MS + 1)
        assertTrue(juniper.remove(wrenOnJuniper.id))
        // After their goodbye, in the same mailbox (a second phone of theirs, a KJB gone wrong): sealed as their KJB seals.
        server.replay(wrenOnJuniper.outBox, HuddleCrypto.encode(HuddleCrypto.seal(HuddleCrypto.decode(wrenOnJuniper.outKey)!!, Messages.encode(Message.Share("late-card", now + testScheduler.currentTime, Card(CardKind.SONG, listOf(bell), note = "after the goodbye"))), wrenOnJuniper.outBox.encodeToByteArray(), random)))
        server.replay(wrenOnJuniper.outBox, HuddleCrypto.encode(HuddleCrypto.seal(HuddleCrypto.decode(wrenOnJuniper.outKey)!!, Messages.encode(Message.Play("late-play", now + testScheduler.currentTime, bell)), wrenOnJuniper.outBox.encodeToByteArray(), random)))
        assertTrue(wren.sync())
        assertTrue(wrenState.now.friends.isEmpty())
        assertEquals(listOf(juniperOnWren.id to "Junco"), wrenState.now.past.map { it.id to it.name })
        assertEquals("both ways, the newest first", listOf("one more", "for the drive"), wren.thread(juniperOnWren.id, 0, 10).map { it.card.note })
        assertEquals(listOf(lantern), wren.friendPlays(juniperOnWren.id, 0, 10).map { it.song })
        assertNull("a card after their goodbye is never kept", wren.card("late-card"))
        server.replay(wrenOnJuniper.outBox, HuddleCrypto.encode(HuddleCrypto.seal(HuddleCrypto.decode(wrenOnJuniper.outKey)!!, Messages.encode(Message.Share("later-card", now + testScheduler.currentTime, Card(CardKind.SONG, listOf(bell), note = "later still"))), wrenOnJuniper.outBox.encodeToByteArray(), random)))
        val reads = server.fetches
        assertTrue(wren.sync())
        assertEquals("a past friend's mailbox is not asked for", reads, server.fetches)
        assertNull(wren.card("later-card"))
        assertEquals(1, wrenState.now.past.size)
    }

    @Test
    fun `only friends still here reach Suggestions, never the plays of a restore whose friends could not be written`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        friends(wren, juniper)
        juniper.played(lantern, now + testScheduler.currentTime)
        wren.sync()
        wrenState.change { it.copy(backupKey = HuddleBackup.newKey("correct horse".toCharArray(), random, rounds = 1_000)) }
        val section = wren.backupSection()!!
        val (newPhone, newState) = phone()
        // The history takes the backup's plays first, then huddle.json cannot be written: nobody is a friend here.
        newState.writable = false
        assertNull(newPhone.restore(section, "correct horse".toCharArray()))
        newState.writable = true
        assertTrue(newState.now.friends.isEmpty())
        assertTrue(HuddleFriends(newPhone).since(0).isEmpty())
    }

    @Test
    fun `Delete history lets a past friend's cards and plays go from the phone and them from Past friends, nobody else's`() = runTest {
        val history = history()
        val (wren, wrenState) = phone("Wren", history = history)
        val (juniper, _) = phone("Juniper")
        val (rook, _) = phone("Rook")
        val (juniperOnWren, _) = friends(wren, juniper, song)
        val (wrenOnRook, rookOnWren) = friends(rook, wren)
        juniper.played(lantern, now + testScheduler.currentTime)
        rook.played(bell, now + testScheduler.currentTime)
        rook.send(wrenOnRook.id, Card(CardKind.SONG, listOf(bell), note = "from Rook"))
        advanceTimeBy(Huddle.UNDO_MS + 1)
        wren.sync()
        assertFalse("a friend still here has no Delete history", wren.deleteHistory(rookOnWren.id))
        assertTrue(wren.remove(juniperOnWren.id))
        history.forgetFails = true
        assertFalse("nothing changes while the history cannot let go", wren.deleteHistory(juniperOnWren.id))
        assertEquals(listOf(juniperOnWren.id), wrenState.now.past.map { it.id })
        assertEquals(1, wren.thread(juniperOnWren.id, 0, 10).size)
        history.forgetFails = false
        val written = wren.cardsWritten.value to wren.playsWritten.value
        assertTrue(wren.deleteHistory(juniperOnWren.id))
        assertTrue(wrenState.now.past.isEmpty())
        assertTrue(wren.thread(juniperOnWren.id, 0, 10).isEmpty())
        assertTrue(wren.friendPlays(juniperOnWren.id, 0, 10).isEmpty())
        assertTrue("the open lists read again", wren.cardsWritten.value > written.first && wren.playsWritten.value > written.second)
        assertEquals("Rook's stay", listOf("from Rook"), wren.thread(rookOnWren.id, 0, 10).map { it.card.note })
        assertEquals(listOf(bell), wren.friendPlays(rookOnWren.id, 0, 10).map { it.song })
        assertFalse("once is enough", wren.deleteHistory(juniperOnWren.id))
        // The rows go before Past friends is written: one that cannot be written keeps the person listed, with nothing
        // left to show, and Delete history again finishes.
        assertTrue(wren.remove(rookOnWren.id))
        wrenState.writable = false
        assertFalse(wren.deleteHistory(rookOnWren.id))
        wrenState.writable = true
        assertEquals(listOf(rookOnWren.id), wrenState.now.past.map { it.id })
        assertTrue(wren.thread(rookOnWren.id, 0, 10).isEmpty())
        assertTrue(wren.deleteHistory(rookOnWren.id))
        assertTrue(wrenState.now.past.isEmpty())
    }

    @Test
    fun `a past friend's plays stay for What they played but no longer reach Suggestions`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (rook, _) = phone("Rook")
        val (juniperOnWren, _) = friends(wren, juniper)
        val (_, rookOnWren) = friends(rook, wren)
        juniper.played(lantern, now + testScheduler.currentTime)
        rook.played(bell, now + testScheduler.currentTime)
        wren.sync()
        assertEquals(setOf(juniperOnWren.id, rookOnWren.id), HuddleFriends(wren).since(0).map { it.friend }.toSet())
        assertTrue(wren.remove(juniperOnWren.id))
        assertEquals(listOf(lantern), wren.friendPlays(juniperOnWren.id, 0, 10).map { it.song })
        assertEquals(listOf(rookOnWren.id), HuddleFriends(wren).since(0).map { it.friend })
    }

    @Test
    fun `a friend you rename keeps the name you gave, until you take it back`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, _) = friends(wren, juniper)
        assertTrue(wren.rename(juniperOnWren.id, "  Junco "))
        assertEquals("Junco", wrenState.now.friends.single().shownName)
        assertEquals("Juniper", wrenState.now.friends.single().name)
        wren.rename(juniperOnWren.id, null)
        assertEquals("Juniper", wrenState.now.friends.single().shownName)
    }

    @Test
    fun `an invite nobody joined goes once the server forgot it, also past its week, and a card is marked opened`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        link(wren)
        wren.sync()
        assertEquals(1, wrenState.now.invites.size)
        advanceTimeBy(Huddle.INVITE_KEPT_MS + 1)
        val asked = server.requests.count { it == "inviteStatus" }
        wren.sync()
        // Changed on purpose (inv1, S2): past its week by this phone's clock, the server is asked once more for a late join.
        assertEquals("an invite past its week is asked about once more", asked + 1, server.requests.count { it == "inviteStatus" })
        assertEquals("kept while the server still has it", 1, wrenState.now.invites.size)

        link(wren)
        server.invites.clear()
        wren.sync()
        assertTrue(wrenState.now.invites.isEmpty())

        juniper.accept(juniper.parse(link(wren, song))!!)
        val received = juniper.cards().single()
        assertTrue(juniper.opened(received.id))
        assertTrue(juniper.cards().single().opened)
    }

    @Test
    fun `a friend who joins late in the invite's week is still added when the inviter's KJB next looks, after the week`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val invite = juniper.parse(link(wren))!!
        advanceTimeBy(Huddle.INVITE_KEPT_MS - 60_000)
        assertTrue(juniper.accept(invite) is Accepted.Joined)
        advanceTimeBy(120_000)
        assertTrue(wren.sync())
        assertEquals(listOf("Juniper"), wrenState.now.friends.map { it.name })
        assertTrue(wrenState.now.invites.isEmpty())
    }

    @Test
    fun `past the newest 20 invites the oldest waiting ones go from the server at the next sync, a join among them is still seen, and one the server did not hear stays`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (rook, _) = phone("Rook")
        val first = juniper.parse(link(wren))!!
        val second = rook.parse(link(wren))!!
        repeat(20) { link(wren) }
        // Juniper joins the oldest before Wren's KJB looks: it is still seen (Grok review of inv1).
        assertTrue(juniper.accept(first) is Accepted.Joined)
        server.silent = setOf("deleteInvite")
        assertTrue(wren.sync())
        assertEquals(listOf("Juniper"), wrenState.now.friends.map { it.name })
        assertEquals("kept while the server did not hear its delete", 21, wrenState.now.invites.size)
        server.silent = emptySet()
        assertTrue(wren.sync())
        assertEquals(20, wrenState.now.invites.size)
        assertEquals(20, server.invites.values.count { it.second == null })
        assertEquals(Accepted.Expired, rook.accept(second))
    }

    @Test
    fun `a link opened again once its invite was used and read says it was used, someone before the read finds it taken, and a friend is told they are friends`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (rook, rookState) = phone("Rook")
        val link = link(wren)
        assertTrue(juniper.accept(juniper.parse(link)!!) is Accepted.Joined)
        assertEquals(Accepted.Taken, rook.accept(rook.parse(link)!!))
        assertTrue(wren.sync())
        // Juniper on a new phone, without the friendship: the same link from the chat.
        val (newJuniper, newState) = phone("Juniper")
        assertEquals(Accepted.Used, newJuniper.accept(newJuniper.parse(link)!!))
        assertTrue(newState.now.friends.isEmpty())
        assertTrue(newState.now.joins.isEmpty())
        assertEquals(Accepted.Used, rook.accept(rook.parse(link)!!))
        assertTrue(rookState.now.friends.isEmpty())
        val asked = server.requests.count { it == "acceptInvite" }
        assertTrue(juniper.accept(juniper.parse(link)!!) is Accepted.Already)
        assertEquals("a friend already is told so without asking the server", asked, server.requests.count { it == "acceptInvite" })
    }

    @Test
    fun `an invite the server no longer has says it expired`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, juniperState) = phone("Juniper")
        val invite = juniper.parse(link(wren, song))!!
        server.invites.clear()
        assertEquals(Accepted.Expired, juniper.accept(invite))
        assertTrue(juniperState.now.friends.isEmpty())
    }

    @Test
    fun `a join that does not open ends the invite, and nobody is added`() = runTest {
        val (wren, wrenState) = phone("Wren")
        link(wren)
        val id = server.invites.keys.single()
        assertEquals(JoinAnswer.JOINED, server.acceptInvite(id, HuddleCrypto.encode(ByteArray(200) { 7 })))
        wren.sync()
        assertTrue(wrenState.now.friends.isEmpty())
        assertTrue(wrenState.now.invites.isEmpty())
        assertTrue(server.invites.isEmpty())
    }

    @Test
    fun `a friend request opens for the member it was for only - the host's accept or one that does not say who it is adds nobody, theirs adds them`() = runTest {
        val (wren, wrenState) = member("Wren")
        val (kit, _) = member("Kit")
        val (auk, aukState) = member("Auk")
        val aukSelf = aukState.now.self!!
        // The host relays the code: an accept of theirs takes the slot, and Wren's KJB adds nobody.
        val readByKit = request(wren, aukSelf)
        assertTrue(kit.accept(kit.parse(readByKit)!!) is Accepted.Joined)
        assertTrue(wren.sync())
        assertTrue(wrenState.now.friends.isEmpty())
        assertTrue(wrenState.now.invites.isEmpty())
        assertTrue("the slot is deleted once read", server.invites.isEmpty())
        assertEquals("Auk finds it taken", Accepted.Used, auk.accept(auk.parse(readByKit)!!))
        // A hello that does not say who it is (a KJB before 4.1) is not Auk.
        val invite = auk.parse(request(wren, aukSelf))!!
        val bare = Invites.join(invite, "Auk", null, random)!!
        assertEquals(JoinAnswer.JOINED, server.acceptInvite(Invites.joinId(invite.token, invite.publicKey), HuddleCrypto.encode(bare.publicKey + bare.hello)))
        assertTrue(wren.sync())
        assertTrue(wrenState.now.friends.isEmpty())
        assertTrue(wrenState.now.invites.isEmpty())
        assertTrue(auk.accept(auk.parse(request(wren, aukSelf))!!) is Accepted.Joined)
        assertTrue(wren.sync())
        assertEquals(listOf(aukSelf), wrenState.now.friends.map { it.self })
        assertTrue(wrenState.now.invites.isEmpty())
        // A friend already, whose KJB did not know the request was Wren's: the slot is used up, nobody is added twice.
        aukState.change { state -> state.copy(friends = state.friends.map { it.copy(self = null) }) }
        assertTrue(auk.accept(auk.parse(request(wren, aukSelf))!!) is Accepted.Joined)
        assertTrue(wren.sync())
        assertEquals(1, wrenState.now.friends.size)
        assertTrue(wrenState.now.invites.isEmpty())
    }

    @Test
    fun `ending friend requests takes each back on the server but the Camp's kept, and one without an answer is asked again at each sync, never by its status`() = runTest {
        val (wren, wrenState) = member("Wren")
        val (auk, aukState) = member("Auk")
        val (kit, kitState) = member("Kit")
        val aukSelf = aukState.now.self!!
        val kitSelf = kitState.now.self!!
        val toAuk = request(wren, aukSelf, "camp-1")
        val toKit = request(wren, kitSelf, "camp-2")
        server.silent = setOf("cancelInvite")
        wren.endRequests(keepCampId = "camp-2")
        assertEquals("ended, kept until the server answers", listOf(true, false), wrenState.now.invites.map { it.ended })
        assertFalse(wren.sync())
        assertFalse(wren.sync())
        assertEquals("asked again at each sync", 3, server.requests.count { it == "cancelInvite" })
        assertEquals("only the open one by its status", 2, server.requests.count { it == "inviteStatus" })
        server.silent = emptySet()
        assertTrue(wren.sync())
        assertEquals(listOf(kitSelf), wrenState.now.invites.map { it.forSelf })
        assertEquals(Accepted.Expired, auk.accept(auk.parse(toAuk)!!))
        // Kit's accept beat the end: a friend all the same, as an invite cancelled too late adds them.
        assertTrue(kit.accept(kit.parse(toKit)!!) is Accepted.Joined)
        wren.endRequests(keepCampId = null)
        assertEquals(listOf(kitSelf), wrenState.now.friends.map { it.self })
        assertTrue(wrenState.now.invites.isEmpty())
        assertTrue(server.invites.isEmpty())
    }

    @Test
    fun `friend requests left from the KJB before end once huddle_json was read, when it could not be at first`() = runTest {
        val (wren, wrenState) = member("Wren")
        val aukSelf = member("Auk").second.now.self!!
        request(wren, aukSelf)
        val read = CompletableDeferred<Unit>()
        val storage = object : HuddleStorage by wrenState {
            override val state = flow {
                if (!read.isCompleted) emit(HuddleState(standIn = true))
                read.await()
                emitAll(wrenState.state)
            }

            override suspend fun untilRead() = read.await()
        }
        val next = Huddle(storage, server, host, hosts, { now + testScheduler.currentTime }, random, backgroundScope, history(), photos = tempPhotos(), opens = { it.picture != null })
        backgroundScope.launch { next.endRequests() }
        runCurrent()
        assertFalse("cancelInvite" in server.requests)
        read.complete(Unit)
        runCurrent()
        assertTrue("taken back on the server", server.invites.isEmpty())
        assertTrue(wrenState.now.invites.isEmpty())
    }

    @Test
    fun `a friend request taken back answers as the server does - kept with no answer or a server before the route, done once gone, the member who accepted, also once a restore brought it back`() = runTest {
        val (wren, wrenState) = member("Wren")
        val (auk, aukState) = member("Auk")
        val (kit, kitState) = member("Kit")
        val aukSelf = aukState.now.self!!
        val kitSelf = kitState.now.self!!
        assertEquals("none to take back is gone at once", Cancelled.Done, wren.cancelRequest(aukSelf))
        assertFalse("cancelInvite" in server.requests)
        val toAuk = request(wren, aukSelf)
        server.online = false
        assertEquals(Cancelled.NoAnswer, wren.cancelRequest(aukSelf))
        server.online = true
        server.cancelRoute = false
        assertEquals("never the old way for a request", Cancelled.NoAnswer, wren.cancelRequest(aukSelf))
        assertFalse("inviteStatus" in server.requests || "deleteInvite" in server.requests)
        assertEquals(1, wrenState.now.invites.size)
        server.cancelRoute = true
        assertEquals(Cancelled.Done, wren.cancelRequest(aukSelf))
        assertTrue(wrenState.now.invites.isEmpty())
        assertEquals(Accepted.Expired, auk.accept(auk.parse(toAuk)!!))
        assertTrue(kit.accept(kit.parse(request(wren, kitSelf))!!) is Accepted.Joined)
        val section = wren.backupSection()!!
        // Kit is written only with the slot: a write that fails keeps it, to be asked again.
        wrenState.writable = false
        assertEquals(Cancelled.NoAnswer, wren.cancelRequest(kitSelf))
        wrenState.writable = true
        assertEquals(1, wrenState.now.invites.size)
        val joined = wren.cancelRequest(kitSelf)
        assertEquals(listOf(kitSelf), wrenState.now.friends.map { it.self })
        assertEquals(Cancelled.Joined(wrenState.now.friends.single()), joined)
        assertTrue(wrenState.now.invites.isEmpty())
        // A restore brings the slot back, read on the server already: Kit is a friend, nobody is added twice.
        wren.restore(section, CharArray(0))
        assertEquals(listOf(true), wrenState.now.invites.map { it.ended })
        assertEquals(joined, wren.cancelRequest(kitSelf))
        assertEquals(listOf(kitSelf), wrenState.now.friends.map { it.self })
        assertTrue(wrenState.now.invites.isEmpty())
    }

    @Test
    fun `a friend request is made once per member - not to a friend, not while your accept of theirs waits, not twice - its code alone, and asking takes them off your stop list`() = runTest {
        val (wren, wrenState) = member("Wren")
        val (auk, aukState) = member("Auk")
        val (kit, kitState) = member("Kit")
        val wrenSelf = wrenState.now.self!!
        val aukSelf = aukState.now.self!!
        val kitSelf = kitState.now.self!!
        assertTrue(wren.stopRequests(aukSelf, true))
        val code = (wren.requestFriend(aukSelf, "camp-1") as Invited.Link).text
        assertFalse(code.contains('#'))
        assertEquals(wrenSelf, auk.parse(code)!!.self)
        assertTrue(wrenState.now.stopped.isEmpty())
        assertEquals(listOf(aukSelf to "camp-1"), wrenState.now.invites.map { it.forSelf to it.campId })
        assertNull("one open already", wren.requestFriend(aukSelf, "camp-1"))
        val fromKit = request(kit, wrenSelf)
        server.online = false
        assertEquals(Accepted.NoAnswer, wren.accept(wren.parse(fromKit)!!, fromKit.substringAfter('#')))
        server.online = true
        assertNull("an accept of theirs waits", wren.requestFriend(kitSelf, "camp-1"))
        assertTrue(auk.accept(auk.parse(code)!!) is Accepted.Joined)
        assertTrue(wren.sync())
        assertEquals(setOf(aukSelf, kitSelf), wrenState.now.friends.map { it.self }.toSet())
        assertNull("a friend", wren.requestFriend(aukSelf, "camp-1"))
        assertEquals("Wren's one request and Kit's", 2, server.requests.count { it == "createInvite" })
    }

    @Test
    fun `a friend request lifts your stop on its member only once made, three are open at most, one taken back once its member is a friend is friends, and one whose end is not written asks the server nothing`() = runTest {
        val (wren, wrenState) = member("Wren")
        val (auk, aukState) = member("Auk")
        val (_, kitState) = member("Kit")
        val aukSelf = aukState.now.self!!
        val kitSelf = kitState.now.self!!
        assertTrue(wren.stopRequests(aukSelf, true))
        server.online = false
        assertEquals(Invited.NoAnswer, wren.requestFriend(aukSelf, "camp-1"))
        assertEquals("no request made: still stopped", listOf(aukSelf), wrenState.now.stopped)
        server.online = true
        val toAuk = (wren.requestFriend(aukSelf, "camp-1") as Invited.Link).text
        assertTrue(wrenState.now.stopped.isEmpty())
        assertNotNull(wren.requestFriend(kitSelf, "camp-1"))
        assertNotNull(wren.requestFriend("s-three".padEnd(22, 'x'), "camp-1"))
        assertEquals("three open at most", Invited.Full, wren.requestFriend("s-four".padEnd(22, 'x'), "camp-1"))
        assertEquals(3, wrenState.now.invites.size)
        server.requests.clear()
        wrenState.writable = false
        assertEquals(Cancelled.NoAnswer, wren.cancelRequest(kitSelf))
        wrenState.writable = true
        assertFalse("cancelInvite" in server.requests)
        assertTrue(auk.accept(auk.parse(toAuk)!!) is Accepted.Joined)
        assertTrue(wren.sync())
        assertTrue(wrenState.now.invites.none { it.forSelf == aukSelf })
        assertEquals(Cancelled.Joined(wrenState.now.friends.single()), wren.cancelRequest(aukSelf))
    }

    @Test
    fun `accepting a member's request first takes back your own to them - kept and nothing sent with no answer or a server before the route, gone goes on, theirs accepted is friends already`() = runTest {
        val (wren, wrenState) = member("Wren")
        val (auk, aukState) = member("Auk")
        val wrenSelf = wrenState.now.self!!
        val aukSelf = aukState.now.self!!
        val toAuk = request(wren, aukSelf)
        val toWren = request(auk, wrenSelf)
        server.silent = setOf("cancelInvite")
        assertEquals(Accepted.NoAnswer, wren.accept(wren.parse(toWren)!!))
        server.silent = emptySet()
        server.cancelRoute = false
        assertEquals(Accepted.NoAnswer, wren.accept(wren.parse(toWren)!!))
        server.cancelRoute = true
        assertFalse("acceptInvite" in server.requests)
        assertTrue(wrenState.now.joins.isEmpty())
        assertEquals(1, wrenState.now.invites.size)
        assertTrue(wren.accept(wren.parse(toWren)!!) is Accepted.Joined)
        assertTrue(wrenState.now.invites.isEmpty())
        // Wren's own was taken back first, so Auk's accept of it finds nothing; Auk's own, accepted by Wren, makes them friends.
        val already = auk.accept(auk.parse(toAuk)!!)
        assertEquals(Accepted.Already(aukState.now.friends.single()), already)
        assertEquals(listOf(wrenSelf), aukState.now.friends.map { it.self })
        assertTrue(aukState.now.invites.isEmpty())
        assertTrue(server.invites.isEmpty())
        assertTrue(wren.sync())
        assertEquals(listOf(aukSelf), wrenState.now.friends.map { it.self })
    }

    @Test
    fun `a sync and a guarded accept at once read the member's accepted request one after the other - one friend, neither waits for ever`() = runTest {
        val (wren, wrenState) = member("Wren")
        val (auk, aukState) = member("Auk")
        val aukSelf = aukState.now.self!!
        assertTrue(auk.accept(auk.parse(request(wren, aukSelf))!!) is Accepted.Joined)
        val plain = link(auk)
        server.inviteDelay = 1_000
        val synced = async { wren.sync() }
        val accepted = async { wren.accept(wren.parse(plain)!!) }
        withTimeout(60_000) {
            assertTrue(synced.await())
            assertEquals(Accepted.Already(wrenState.now.friends.single()), accepted.await())
        }
        assertEquals(listOf(aukSelf), wrenState.now.friends.map { it.self })
        assertFalse("the second finds the slot gone, never asks about it", "cancelInvite" in server.requests)
    }

    @Test
    fun `a plain invite taken back asks the new route, a server before it the old way, and with no answer it stays`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (kit, _) = phone("Kit")
        link(wren)
        server.cancelRoute = false
        assertEquals(Cancelled.Done, wren.cancel(wrenState.now.invites.single().token))
        assertEquals(listOf("cancelInvite", "inviteStatus", "deleteInvite"), server.requests.drop(1))
        server.cancelRoute = true
        link(wren)
        server.requests.clear()
        server.silent = setOf("cancelInvite")
        assertEquals(Cancelled.NoAnswer, wren.cancel(wrenState.now.invites.single().token))
        assertEquals(listOf("cancelInvite"), server.requests)
        server.silent = emptySet()
        assertEquals(Cancelled.Done, wren.cancel(wrenState.now.invites.single().token))
        assertTrue(server.invites.isEmpty())
        val accepted = kit.accept(kit.parse(link(wren))!!)
        assertTrue(accepted is Accepted.Joined)
        val joined = wren.cancel(wrenState.now.invites.single().token)
        assertEquals(Cancelled.Joined(wrenState.now.friends.single()), joined)
        assertTrue(server.invites.isEmpty())
    }

    @Test
    fun `on a server before invites-cancel, a plain invite a friend accepted meanwhile adds them the old way, and a request ended stays open, asked again, never deleted`() = runTest {
        val (wren, wrenState) = member("Wren")
        val (kit, _) = phone("Kit")
        val (auk, aukState) = member("Auk")
        val aukSelf = aukState.now.self!!
        server.cancelRoute = false
        assertTrue(kit.accept(kit.parse(link(wren))!!) is Accepted.Joined)
        server.requests.clear()
        val joined = wren.cancel(wrenState.now.invites.single().token)
        assertEquals(Cancelled.Joined(wrenState.now.friends.single()), joined)
        assertEquals(listOf("cancelInvite", "inviteStatus", "deleteInvite"), server.requests)
        assertTrue(server.invites.isEmpty())
        val toAuk = request(wren, aukSelf)
        server.requests.clear()
        wren.endRequests()
        assertFalse(wren.sync())
        assertEquals(listOf(true), wrenState.now.invites.map { it.ended })
        assertEquals(2, server.requests.count { it == "cancelInvite" })
        assertFalse("inviteStatus" in server.requests || "deleteInvite" in server.requests)
        // Open on the server all along: Auk's accept lands, and a server with the route makes them friends.
        assertTrue(auk.accept(auk.parse(toAuk)!!) is Accepted.Joined)
        server.cancelRoute = true
        assertTrue(wren.sync())
        assertTrue(wrenState.now.friends.any { it.self == aukSelf })
        assertTrue(wrenState.now.invites.isEmpty())
    }

    @Test
    fun `a Camp join is sent again at each sync until the server answers - joined adds the friend though an invite got no answer, gone ends it past a week too, and it outlives the joins trim`() = runTest {
        val (wren, wrenState) = member("Wren")
        val (auk, aukState) = member("Auk")
        val (kit, kitState) = member("Kit")
        val wrenSelf = wrenState.now.self!!
        val aukSelf = aukState.now.self!!
        link(wren)
        val toWren = request(auk, wrenSelf)
        server.lostAccepts = 1
        assertEquals(Accepted.NoAnswer, wren.accept(wren.parse(toWren)!!, toWren.substringAfter('#')))
        assertEquals(listOf(toWren.substringAfter('#')), wrenState.now.joins.map { it.code })
        server.silent = setOf("inviteStatus")
        assertFalse(wren.sync())
        assertEquals(listOf(aukSelf), wrenState.now.friends.map { it.self })
        assertTrue(wrenState.now.joins.isEmpty())
        assertEquals("the invite with no answer stays", 1, wrenState.now.invites.size)
        server.silent = emptySet()
        val fromKit = request(kit, wrenSelf)
        server.online = false
        assertEquals(Accepted.NoAnswer, wren.accept(wren.parse(fromKit)!!, fromKit.substringAfter('#')))
        assertEquals("Accept again sends the same join", Accepted.NoAnswer, wren.accept(wren.parse(fromKit)!!, fromKit.substringAfter('#')))
        assertEquals(1, wrenState.now.joins.size)
        server.online = true
        val fromKitPlain = link(kit)
        server.online = false
        wrenState.change { state -> state.copy(joins = state.joins + (1..20).map { PendingJoin("join-$it", "data", "out", "in", "ok", "ik", "Friend $it") }) }
        assertEquals(Accepted.NoAnswer, wren.accept(wren.parse(fromKitPlain)!!))
        assertEquals("plain joins past the newest 20 go, a Camp join stays", listOf(true) + List(20) { false }, wrenState.now.joins.map { it.code != null })
        wrenState.change { state -> state.copy(joins = state.joins.filter { it.code != null }) }
        server.online = true
        assertEquals(Cancelled.Done, kit.cancelRequest(wrenSelf))
        advanceTimeBy(Huddle.INVITE_KEPT_MS + 1)
        wren.sync()
        assertTrue(wrenState.now.joins.isEmpty())
        assertEquals(listOf(aukSelf), wrenState.now.friends.map { it.self })
    }

    @Test
    fun `friend requests stay out of the invites trim, so only plain invites past the newest 20 go`() = runTest {
        val (wren, wrenState) = member("Wren")
        request(wren, "Auk".padEnd(22, '0'))
        repeat(21) { link(wren) }
        assertTrue(wren.sync())
        assertEquals(21, wrenState.now.invites.size)
        assertEquals("Auk".padEnd(22, '0'), wrenState.now.invites.first().forSelf)
    }

    @Test
    fun `stopping a member's friend requests is kept, the newest last, at most 200, taken back with Undo, and a restore adds a backup's to the phone's`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val auk = "Auk".padEnd(22, '0')
        val kit = "Kit".padEnd(22, '0')
        assertTrue(wren.stopRequests(auk, true))
        assertTrue(wren.stopRequests(kit, true))
        assertTrue(wren.stopRequests(auk, true))
        assertEquals(listOf(kit, auk), wrenState.now.stopped)
        assertTrue(wren.stopRequests(auk, false))
        assertEquals(listOf(kit), wrenState.now.stopped)
        val many = (1..HuddleState.STOPPED_MAX).map { "s$it".padStart(22, '0') }
        many.forEach { assertTrue(wren.stopRequests(it, true)) }
        assertEquals(many, wrenState.now.stopped)
        val (newPhone, newState) = phone(storage = MemoryHuddle(HuddleState(name = "Wren", stopped = listOf(auk))))
        assertEquals(0, newPhone.restore(wren.backupSection()!!, CharArray(0))?.friends)
        assertEquals(many.drop(1) + auk, newState.now.stopped)
    }

    @Test
    fun `a phone without friends or invites never asks the server`() = runTest {
        val (wren, _) = phone("Wren")
        assertTrue(wren.sync())
        wren.played(bell, now)
        assertTrue(server.requests.isEmpty())
    }

    @Test
    fun `in front KJB keeps one read held, the next asked as soon as one answers, so a friend's pause shows at once, and never in the background`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, _) = friends(wren, juniper)
        val before = server.fetches
        val front = wren.syncWhileInFront()
        runCurrent()
        assertEquals(before + 1, server.fetches)
        // Nothing lands: the read is held its whole wait, then the next one is asked at once.
        advanceTimeBy(Huddle.WAIT_MS - 1)
        runCurrent()
        assertEquals(before + 1, server.fetches)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(before + 2, server.fetches)
        // Juniper pauses: Wren's held read answers with it, once the burst's half second is over.
        juniper.listening(NowState.PAUSED, 30_000, now + testScheduler.currentTime) { bell to false }
        advanceTimeBy(Huddle.NOW_GAP_MS)
        runCurrent()
        assertEquals(NowState.PAUSED, wren.state.first().live[juniperOnWren.id]?.state)
        assertEquals(before + 3, server.fetches)

        front.cancel()
        advanceTimeBy(3 * Huddle.HOUR_MS)
        runCurrent()
        assertEquals(before + 3, server.fetches)
    }

    @Test
    fun `a now goes to each friend you share with, the newest of a burst only, never kept on the phone`() = runTest {
        val (wren, _) = phone("Wren")
        val (rook, _) = phone("Rook")
        val (juniper, juniperState) = phone("Juniper")
        val (_, wrenOnJuniper) = friends(wren, juniper)
        val (_, rookOnJuniper) = friends(rook, juniper)
        juniper.sharePlays(rookOnJuniper.id, false)
        val sends = server.requests.count { it == "send" }
        juniper.listening(NowState.PLAYING, 0, now) { lantern to false }
        advanceTimeBy(100)
        // A skip right after: only the newest goes.
        juniper.listening(NowState.PLAYING, 0, now + 100) { bell to false }
        advanceTimeBy(Huddle.NOW_GAP_MS - 1)
        runCurrent()
        assertEquals(sends, server.requests.count { it == "send" })
        advanceTimeBy(1)
        runCurrent()
        assertEquals(sends + 1, server.requests.count { it == "send" })
        assertEquals(listOf(Kind.NOW), server.waiting(wrenOnJuniper.outBox).map { server.kinds[it.seq] })
        assertTrue("not to a friend you stopped sharing with", server.waiting(rookOnJuniper.outBox).isEmpty())
        assertTrue("never kept on the phone", juniperState.now.outbox.isEmpty())
        wren.sync()
        assertEquals(listOf(bell), wren.state.first().live.values.map { it.song })
    }

    @Test
    fun `a now without an answer goes again after 2 s, 5 s, 15 s, 30 s and 60 s while it is the newest, never kept on the phone`() = runTest {
        val (wren, _) = phone("Wren")
        val (rook, _) = phone("Rook")
        val (juniper, juniperState) = phone("Juniper")
        val (_, wrenOnJuniper) = friends(wren, juniper)
        friends(rook, juniper)
        val sends = { server.requests.count { it == "send" } }
        val before = sends()
        server.online = false
        juniper.listening(NowState.PAUSED, 9_000, now) { lantern to false }
        advanceTimeBy(Huddle.NOW_GAP_MS)
        runCurrent()
        assertEquals("one to each friend", before + 2, sends())
        // The last try is under 2 minutes after the pause: before a friend lets the "playing" it replaces go (150 s).
        for ((tries, wait) in listOf(2_000L, 5_000L, 15_000L, 30_000L, 60_000L).withIndex()) {
            advanceTimeBy(wait - 1)
            runCurrent()
            assertEquals(before + 2 + 2 * tries, sends())
            advanceTimeBy(1)
            runCurrent()
            assertEquals("try ${tries + 2}", before + 4 + 2 * tries, sends())
        }
        advanceTimeBy(Huddle.HOUR_MS)
        runCurrent()
        assertEquals("then the next change or heartbeat replaces it", before + 12, sends())
        assertTrue("never kept on the phone", juniperState.now.outbox.isEmpty())

        // Back after the first try: the second reaches both, and no more go.
        juniper.listening(NowState.PLAYING, 9_000, now + testScheduler.currentTime) { lantern to false }
        advanceTimeBy(Huddle.NOW_GAP_MS + 2_000 - 1)
        runCurrent()
        server.online = true
        advanceTimeBy(1)
        runCurrent()
        advanceTimeBy(Huddle.HOUR_MS)
        runCurrent()
        assertEquals(before + 16, sends())
        assertEquals(listOf(Kind.NOW), server.waiting(wrenOnJuniper.outBox).map { server.kinds[it.seq] })

        // A newer one in the meantime: only the newer is tried again.
        server.online = false
        juniper.listening(NowState.PAUSED, 20_000, now + testScheduler.currentTime) { lantern to false }
        advanceTimeBy(Huddle.NOW_GAP_MS + 1_000)
        juniper.listening(NowState.PLAYING, 20_000, now + testScheduler.currentTime) { lantern to false }
        advanceTimeBy(Huddle.NOW_GAP_MS + 1_000)
        runCurrent()
        assertEquals("the first's try at 2 s did not go", before + 20, sends())
    }

    @Test
    fun `what a held read brings from a friend removed meanwhile is dropped, never kept or acknowledged`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        val reading = async { wren.sync(Huddle.WAIT_MS) }
        runCurrent()
        assertTrue(wren.remove(juniperOnWren.id))
        val acks = server.requests.count { it == "ack" }
        // Juniper has not read the goodbye yet: a card lands in the box the held read asked for.
        juniper.send(wrenOnJuniper.id, song)
        advanceTimeBy(Huddle.UNDO_MS + 1)
        runCurrent()
        assertTrue(reading.isCompleted)
        assertTrue(wrenState.now.inbox.isEmpty())
        // Nor in the history, which keeps a read's cards before huddle.json.
        assertTrue(wren.cards().isEmpty())
        assertEquals("nothing of theirs read on: no acknowledgement", acks, server.requests.count { it == "ack" })
    }

    @Test
    fun `with no song of yours to share, a book or a podcast, friends who saw your last one see it stop`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, _) = friends(wren, juniper)
        juniper.listening(NowState.PLAYING, 0, now) { lantern to false }
        advanceTimeBy(Huddle.NOW_GAP_MS + 1)
        wren.sync()
        assertEquals(NowState.PLAYING, wren.state.first().live[juniperOnWren.id]?.state)
        juniper.listening(NowState.PLAYING, 0, now + 1_000) { null }
        advanceTimeBy(Huddle.NOW_GAP_MS + 1)
        wren.sync()
        assertEquals(Message.Now("-", now + testScheduler.currentTime - 1, lantern, NowState.STOPPED, 0), wren.state.first().live[juniperOnWren.id]?.copy(id = "-"))
        val sends = server.requests.count { it == "send" }
        juniper.listening(NowState.PLAYING, 0, now + 2_000) { null }
        advanceTimeBy(Huddle.HOUR_MS)
        assertEquals("told once", sends, server.requests.count { it == "send" })
    }

    @Test
    fun `Listen privately tells friends who saw your song that it stopped, and nothing more until it is off`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, _) = friends(wren, juniper)
        juniper.listening(NowState.PLAYING, 0, now) { lantern to false }
        advanceTimeBy(Huddle.NOW_GAP_MS + 1)
        juniper.listenPrivately(now + Huddle.HOUR_MS)
        advanceTimeBy(Huddle.NOW_GAP_MS + 1)
        wren.sync()
        assertEquals(NowState.STOPPED, wren.state.first().live[juniperOnWren.id]?.state)
        val sends = server.requests.count { it == "send" }
        juniper.listening(NowState.PLAYING, 0, now + 5_000) { bell to false }
        advanceTimeBy(Huddle.HOUR_MS)
        assertEquals(sends, server.requests.count { it == "send" })
        juniper.listenPrivately(null)
        juniper.listening(NowState.PLAYING, 0, now + testScheduler.currentTime) { bell to false }
        advanceTimeBy(Huddle.NOW_GAP_MS + 1)
        wren.sync()
        assertEquals(bell, wren.state.first().live[juniperOnWren.id]?.song)
        assertEquals(NowState.PLAYING, wren.state.first().live[juniperOnWren.id]?.state)
    }

    @Test
    fun `KJB opened finds each friend's newest now at once, and a read held after it waits for a newer one`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, _) = friends(wren, juniper)
        juniper.listening(NowState.PLAYING, 30_000, now) { bell to false }
        advanceTimeBy(Huddle.NOW_GAP_MS + 1)
        assertTrue(wren.sync())
        // Wren's KJB starts again: nothing in memory, Juniper's now still on the server.
        val (opened, _) = phone(storage = wrenState)
        assertTrue(opened.sync())
        assertEquals(NowState.PLAYING, opened.state.first().live[juniperOnWren.id]?.state)
        val reading = async { opened.sync(Huddle.WAIT_MS) }
        advanceTimeBy(Huddle.WAIT_MS / 2)
        runCurrent()
        assertFalse("held past the now it has", reading.isCompleted)
        juniper.listening(NowState.PAUSED, 40_000, now + testScheduler.currentTime) { bell to false }
        advanceTimeBy(Huddle.NOW_GAP_MS)
        runCurrent()
        assertTrue(reading.isCompleted)
        assertEquals(NowState.PAUSED, opened.state.first().live[juniperOnWren.id]?.state)
    }

    @Test
    fun `KJB back in front while a read is held waits for its answer, never holding a second`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, _) = friends(wren, juniper)
        val before = server.fetches
        val front = wren.syncWhileInFront()
        runCurrent()
        front.cancel()
        val again = wren.syncWhileInFront()
        runCurrent()
        assertEquals("the read held from before answers first", before + 1, server.fetches)
        juniper.listening(NowState.PAUSED, 9_000, now + testScheduler.currentTime) { lantern to false }
        advanceTimeBy(Huddle.NOW_GAP_MS)
        runCurrent()
        assertEquals(NowState.PAUSED, wren.state.first().live[juniperOnWren.id]?.state)
        assertEquals("then one read held again", before + 2, server.fetches)
        advanceTimeBy(Huddle.WAIT_MS - 1)
        runCurrent()
        assertEquals(before + 2, server.fetches)
        again.cancel()
    }

    @Test
    fun `a friend's now is as old as the server says, whatever their phone's clock says`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper", ahead = -5 * 60_000L)
        val (juniperOnWren, _) = friends(wren, juniper)
        val sent = now + testScheduler.currentTime + Huddle.NOW_GAP_MS
        juniper.listening(NowState.PLAYING, 30_000, now - 5 * 60_000L + testScheduler.currentTime) { bell to false }
        advanceTimeBy(Huddle.NOW_GAP_MS + 1)
        wren.sync()
        assertEquals(sent, wren.state.first().live[juniperOnWren.id]?.at)
    }

    @Test
    fun `a removed friend's now goes from memory with them`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, _) = friends(wren, juniper)
        juniper.listening(NowState.PLAYING, 0, now) { bell to false }
        advanceTimeBy(Huddle.NOW_GAP_MS + 1)
        wren.sync()
        assertEquals(setOf(juniperOnWren.id), wren.state.first().live.keys)
        assertEquals(setOf(juniperOnWren.id), wren.state.first().playingSince.keys)
        assertTrue(wren.remove(juniperOnWren.id))
        assertTrue(wren.state.first().live.isEmpty())
        assertTrue("when they began playing too (Grok review, ho1)", wren.state.first().playingSince.isEmpty())
    }

    @Test
    fun `a now tells friends when this playing began and when playing last stopped, and neither while you listen privately`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, _) = friends(wren, juniper)
        val told = suspend { wren.state.first().live.getValue(juniperOnWren.id) }
        val began = now + testScheduler.currentTime
        juniper.listening(NowState.PLAYING, 40_000, began) { lantern to false }
        advanceTimeBy(Huddle.NOW_GAP_MS + 1)
        wren.sync()
        assertEquals("when the player began, on Juniper's clock", began, told().playingSince)
        assertNull(told().lastPlayed)
        // Their next song, a seek, and its cover's own now: the same stretch.
        juniper.listening(NowState.PLAYING, 0, now + testScheduler.currentTime) { bell to false }
        advanceTimeBy(Huddle.NOW_GAP_MS + 1)
        juniper.listening(NowState.PLAYING, 90_000, now + testScheduler.currentTime) { bell to false }
        advanceTimeBy(Huddle.COVER_AFTER_MS + 1)
        wren.sync()
        assertEquals(began, told().playingSince)
        // Paused, then stopped: when playing stopped, the pause.
        val paused = now + testScheduler.currentTime
        juniper.listening(NowState.PAUSED, 95_000, paused) { bell to false }
        advanceTimeBy(Huddle.NOW_GAP_MS + 1)
        wren.sync()
        assertEquals(NowState.PAUSED, told().state)
        assertNull(told().playingSince)
        assertEquals(paused, told().lastPlayed)
        juniper.listening(NowState.STOPPED, 95_000, now + testScheduler.currentTime) { bell to false }
        advanceTimeBy(Huddle.NOW_GAP_MS + 1)
        wren.sync()
        assertEquals(NowState.STOPPED, told().state)
        assertEquals(paused, told().lastPlayed)
        // Playing again: a new stretch.
        val again = now + testScheduler.currentTime
        juniper.listening(NowState.PLAYING, 0, again) { lantern to false }
        advanceTimeBy(Huddle.NOW_GAP_MS + 1)
        wren.sync()
        assertEquals(again, told().playingSince)
        // Listen privately: the stop it tells says neither.
        juniper.listenPrivately(now + Huddle.HOUR_MS * 2)
        advanceTimeBy(Huddle.NOW_GAP_MS + 1)
        wren.sync()
        assertEquals(NowState.STOPPED, told().state)
        assertNull(told().playingSince)
        assertNull(told().lastPlayed)
    }

    /** The nows and plays waiting for this friend, as their KJB reads them, the oldest first. */
    private fun Friend.told(): List<Message> = server.waiting(outBox).mapNotNull { posted ->
        HuddleCrypto.open(HuddleCrypto.decode(outKey)!!, HuddleCrypto.decode(posted.data)!!, outBox.encodeToByteArray())?.let(Messages::decode)
    }.filter { it is Message.Now || it is Message.Play }

    @Test
    fun `a song never goes out while you listen privately, though the read before it could not say so`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, juniperState) = phone("Juniper")
        val (_, wrenOnJuniper) = friends(wren, juniper)
        juniper.listenPrivately(HuddleState.FOREVER)
        advanceTimeBy(Huddle.HOUR_MS)
        juniperState.standIns = 1
        juniper.listening(NowState.PLAYING, 0, now) { lantern to false }
        advanceTimeBy(Huddle.HOUR_MS)
        assertEquals(0, juniperState.standIns)
        assertEquals(emptyList<Message>(), wrenOnJuniper.told())
        // Nor as a song that stopped: Wren never saw it.
        juniper.listenPrivately(HuddleState.FOREVER)
        juniper.listening(NowState.STOPPED, 0, now) { null }
        advanceTimeBy(Huddle.HOUR_MS)
        assertEquals(emptyList<Message>(), wrenOnJuniper.told())
    }

    @Test
    fun `a now after Listen privately says nothing of when the playing it hid began`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, juniperState) = phone("Juniper")
        val (_, wrenOnJuniper) = friends(wren, juniper)
        val began = suspend {
            val at = now + testScheduler.currentTime
            juniper.listening(NowState.PLAYING, 0, at) { bell to false }
            advanceTimeBy(Huddle.NOW_GAP_MS + 1)
            assertEquals(at, (wrenOnJuniper.told().single() as Message.Now).playingSince)
        }
        // Hidden as it was about to go.
        juniper.listenPrivately(HuddleState.FOREVER)
        advanceTimeBy(Huddle.HOUR_MS)
        juniperState.standIns = 1
        juniper.listening(NowState.PLAYING, 0, now + testScheduler.currentTime) { lantern to false }
        advanceTimeBy(Huddle.HOUR_MS)
        juniper.listenPrivately(null)
        began()

        // Made while you shared with nobody, so never sent, then hidden.
        juniper.listening(NowState.STOPPED, 0, now + testScheduler.currentTime) { bell to false }
        advanceTimeBy(Huddle.HOUR_MS)
        juniper.sharePlays(wrenOnJuniper.id, false)
        juniper.listening(NowState.PLAYING, 0, now + testScheduler.currentTime) { lantern to false }
        advanceTimeBy(Huddle.HOUR_MS)
        juniper.listenPrivately(HuddleState.FOREVER)
        advanceTimeBy(Huddle.HOUR_MS)
        juniper.listenPrivately(null)
        juniper.sharePlays(wrenOnJuniper.id, true)
        began()
    }

    @Test
    fun `a now tried again stops once you listen privately, and only the stop of a song that was sent goes`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, juniperState) = phone("Juniper")
        val (_, wrenOnJuniper) = friends(wren, juniper)
        server.online = false
        juniper.listening(NowState.PLAYING, 0, now) { lantern to false }
        advanceTimeBy(Huddle.NOW_GAP_MS + 1)
        // Privately with no word to the player's nows, as a restored backup turns it on.
        juniperState.change { it.copy(privateUntil = HuddleState.FOREVER) }
        server.online = true
        advanceTimeBy(Huddle.HOUR_MS)
        assertEquals(emptyList<Message>(), wrenOnJuniper.told())

        juniper.listenPrivately(HuddleState.FOREVER)
        advanceTimeBy(Huddle.NOW_GAP_MS + 1)
        assertEquals(listOf(NowState.STOPPED to lantern), wrenOnJuniper.told().map { (it as Message.Now).state to it.song })
    }

    @Test
    fun `a song still waiting behind a slow send as you turn on Listen privately is never told, not even as stopped`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (_, wrenOnJuniper) = friends(wren, juniper)
        server.sendDelays = mapOf(wrenOnJuniper.outBox to 10_000L)
        juniper.listening(NowState.PLAYING, 0, now) { lantern to false }
        advanceTimeBy(1_000)
        juniper.listening(NowState.PLAYING, 0, now + 1_000) { bell to false }
        advanceTimeBy(1_000)
        juniper.listenPrivately(HuddleState.FOREVER)
        advanceTimeBy(Huddle.HOUR_MS)
        assertEquals(listOf(NowState.STOPPED to lantern), wrenOnJuniper.told().map { (it as Message.Now).state to it.song })
    }

    /** Each now this friend is sent from here on, in order, those a newer one replaces on the server too. */
    private fun nowsTo(vararg friends: Friend): List<List<Pair<NowState, CardSong>>> {
        val sent = friends.map { ArrayList<Pair<NowState, CardSong>>() }
        server.holdBack = { box, data ->
            friends.forEachIndexed { i, friend ->
                if (friend.outBox == box) {
                    val message = HuddleCrypto.open(HuddleCrypto.decode(friend.outKey)!!, HuddleCrypto.decode(data)!!, box.encodeToByteArray())?.let(Messages::decode)
                    if (message is Message.Now) sent[i] += message.state to message.song
                }
            }
            false
        }
        return sent
    }

    @Test
    fun `each friend sees the last song they were sent stop as you turn on Listen privately`() = runTest {
        val (juniper, _) = phone("Juniper")
        val (_, wren) = friends(phone("Wren").first, juniper)
        val (_, kit) = friends(phone("Kit").first, juniper)
        val (toWren, toKit) = nowsTo(wren, kit)
        server.sendDelays = mapOf(wren.outBox to 10_000L)
        juniper.listening(NowState.PLAYING, 0, now) { lantern to false }
        advanceTimeBy(1_000)
        juniper.listening(NowState.PLAYING, 0, now + 1_000) { bell to false }
        advanceTimeBy(1_000)
        juniper.listenPrivately(HuddleState.FOREVER)
        advanceTimeBy(Huddle.HOUR_MS)
        assertEquals(listOf(NowState.PLAYING to lantern, NowState.STOPPED to lantern), toWren)
        assertEquals(listOf(NowState.PLAYING to lantern, NowState.PLAYING to bell, NowState.STOPPED to bell), toKit)
    }

    @Test
    fun `a friend you share with again hears nothing of the song you hide before it went to them`() = runTest {
        val (juniper, _) = phone("Juniper")
        val (_, wren) = friends(phone("Wren").first, juniper)
        val (_, kit) = friends(phone("Kit").first, juniper)
        val (toWren, toKit) = nowsTo(wren, kit)
        juniper.sharePlays(wren.id, false)
        juniper.listening(NowState.PLAYING, 0, now) { bell to false }
        advanceTimeBy(1_000)
        juniper.sharePlays(wren.id, true)
        juniper.listenPrivately(HuddleState.FOREVER)
        advanceTimeBy(Huddle.HOUR_MS)
        assertEquals(emptyList<Pair<NowState, CardSong>>(), toWren)
        assertEquals(listOf(NowState.PLAYING to bell, NowState.STOPPED to bell), toKit)
    }

    @Test
    fun `a friend not shared with for a song is told only the song they were sent stopped`() = runTest {
        val (juniper, _) = phone("Juniper")
        val (_, wren) = friends(phone("Wren").first, juniper)
        val (_, kit) = friends(phone("Kit").first, juniper)
        val (toWren, toKit) = nowsTo(wren, kit)
        juniper.listening(NowState.PLAYING, 0, now) { lantern to false }
        advanceTimeBy(1_000)
        juniper.sharePlays(wren.id, false)
        juniper.listening(NowState.PLAYING, 0, now + 1_000) { bell to false }
        advanceTimeBy(1_000)
        juniper.sharePlays(wren.id, true)
        juniper.listenPrivately(HuddleState.FOREVER)
        advanceTimeBy(Huddle.HOUR_MS)
        assertEquals(listOf(NowState.PLAYING to lantern, NowState.STOPPED to lantern), toWren)
        assertEquals(listOf(NowState.PLAYING to lantern, NowState.PLAYING to bell, NowState.STOPPED to bell), toKit)
    }

    @Test
    fun `a song the server refused for a friend is never told them as stopped, the one they were sent before is`() = runTest {
        val (juniper, _) = phone("Juniper")
        val (_, wren) = friends(phone("Wren").first, juniper)
        val (toWren) = nowsTo(wren)
        juniper.listening(NowState.PLAYING, 0, now) { lantern to false }
        advanceTimeBy(1_000)
        server.refusing = setOf("send")
        juniper.listening(NowState.PLAYING, 0, now + 1_000) { bell to false }
        advanceTimeBy(1_000)
        server.refusing = emptySet()
        juniper.listenPrivately(HuddleState.FOREVER)
        advanceTimeBy(Huddle.HOUR_MS)
        assertEquals(listOf(NowState.PLAYING to lantern, NowState.STOPPED to lantern), toWren)
    }

    @Test
    fun `a friend whose first song from you the server refused hears nothing as you turn on Listen privately`() = runTest {
        val (juniper, _) = phone("Juniper")
        val (_, wren) = friends(phone("Wren").first, juniper)
        val (toWren) = nowsTo(wren)
        server.refusing = setOf("send")
        juniper.listening(NowState.PLAYING, 0, now) { bell to false }
        advanceTimeBy(1_000)
        server.refusing = emptySet()
        juniper.listenPrivately(HuddleState.FOREVER)
        advanceTimeBy(Huddle.HOUR_MS)
        assertEquals(emptyList<Pair<NowState, CardSong>>(), toWren)
    }

    @Test
    fun `a stop without an answer goes with the next word while the friend may still see the song, and once`() = runTest {
        for (state in listOf(NowState.PLAYING, NowState.PAUSED)) {
            val (juniper, _) = phone("Juniper")
            val (_, wren) = friends(phone("Wren").first, juniper)
            val (toWren) = nowsTo(wren)
            val at = { now + testScheduler.currentTime }
            juniper.listening(state, 0, at()) { lantern to false }
            advanceTimeBy(1_000)
            server.online = false
            juniper.listenPrivately(HuddleState.FOREVER)
            advanceTimeBy(30_000)
            juniper.listening(NowState.PLAYING, 60_000, at()) { lantern to false }
            advanceTimeBy(1_000)
            server.online = true
            advanceTimeBy(10_000)
            assertEquals(listOf(state to lantern, NowState.STOPPED to lantern), toWren)
            juniper.listening(NowState.PLAYING, 120_000, at()) { lantern to false }
            advanceTimeBy(Huddle.HOUR_MS)
            assertEquals("answered, so never again", listOf(state to lantern, NowState.STOPPED to lantern), toWren)
        }
    }

    @Test
    fun `a stop without an answer is let go once the friend no longer sees the song`() = runTest {
        for ((state, shownMs) in listOf(NowState.PLAYING to 150_000L, NowState.PAUSED to 10 * 60_000L)) {
            val (juniper, _) = phone("Juniper")
            val (_, wren) = friends(phone("Wren").first, juniper)
            val (toWren) = nowsTo(wren)
            juniper.listening(state, 0, now + testScheduler.currentTime) { lantern to false }
            advanceTimeBy(1_000)
            server.online = false
            juniper.listenPrivately(HuddleState.FOREVER)
            repeat((shownMs / 60_000).toInt() + 1) {
                advanceTimeBy(60_000)
                juniper.listening(NowState.PLAYING, 0, now + testScheduler.currentTime) { lantern to false }
            }
            advanceTimeBy(1_000)
            server.online = true
            advanceTimeBy(Huddle.HOUR_MS)
            juniper.listening(NowState.PLAYING, 0, now + testScheduler.currentTime) { lantern to false }
            advanceTimeBy(Huddle.HOUR_MS)
            assertEquals(listOf(state to lantern), toWren)
        }
    }

    @Test
    fun `a cover nobody got as sharing was off goes with the song's next now once it is on again`() = runTest {
        // Off before the cover's now, then as it waits behind the song's slow send.
        for ((slowMs, offAfterMs) in listOf(0L to 1_000L, 10_000L to 6_000L)) {
            val (juniper, _) = phone("Juniper")
            val (_, wren) = friends(phone("Wren").first, juniper)
            val jpeg = byteArrayOf(-1, -40, -1, -32, 7, 7)
            server.sendDelays = mapOf(wren.outBox to slowMs)
            juniper.listening(NowState.PLAYING, 0, now + testScheduler.currentTime, { CoverFound.Own(jpeg) }) { lantern to false }
            advanceTimeBy(offAfterMs)
            juniper.sharePlays(wren.id, false)
            advanceTimeBy(20_000)
            juniper.sharePlays(wren.id, true)
            assertNull((wren.told().single() as Message.Now).cover)
            juniper.listening(NowState.PLAYING, 60_000, now + testScheduler.currentTime, { CoverFound.Own(jpeg) }) { lantern to false }
            advanceTimeBy(20_000)
            assertArrayEquals(jpeg, (wren.told().single() as Message.Now).cover?.jpeg)
        }
    }

    @Test
    fun `a cover one friend got goes again when the other was skipped as it went, whether it was tried once or twice`() = runTest {
        for (triedTwice in listOf(false, true)) {
            val (juniper, _) = phone("Juniper")
            val (_, wren) = friends(phone("Wren").first, juniper)
            val (_, kit) = friends(phone("Kit").first, juniper)
            val jpeg = byteArrayOf(-1, -40, -1, -32, 7, 7)
            server.sendDelays = mapOf(wren.outBox to 10_000L)
            juniper.listening(NowState.PLAYING, 0, now + testScheduler.currentTime, { CoverFound.Own(jpeg) }) { lantern to false }
            advanceTimeBy(5_200)
            server.online = !triedTwice
            advanceTimeBy(800)
            server.online = true
            juniper.sharePlays(wren.id, false)
            advanceTimeBy(20_000)
            assertNull((wren.told().single() as Message.Now).cover)
            assertArrayEquals(jpeg, (kit.told().single() as Message.Now).cover?.jpeg)
            juniper.sharePlays(wren.id, true)
            juniper.listening(NowState.PLAYING, 60_000, now + testScheduler.currentTime, { CoverFound.Own(jpeg) }) { lantern to false }
            advanceTimeBy(20_000)
            assertArrayEquals(jpeg, (wren.told().single() as Message.Now).cover?.jpeg)
        }
    }

    @Test
    fun `a song still waiting behind a slow send to a friend you stop sharing with never goes to them`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (_, wrenOnJuniper) = friends(wren, juniper)
        server.sendDelays = mapOf(wrenOnJuniper.outBox to 10_000L)
        juniper.listening(NowState.PLAYING, 0, now) { lantern to false }
        advanceTimeBy(1_000)
        juniper.listening(NowState.PLAYING, 0, now + 1_000) { bell to false }
        advanceTimeBy(1_000)
        juniper.sharePlays(wrenOnJuniper.id, false)
        advanceTimeBy(Huddle.HOUR_MS)
        assertEquals(listOf(lantern), wrenOnJuniper.told().map { (it as Message.Now).song })
    }

    @Test
    fun `plays still waiting as the outbox goes out are dropped once you listen privately`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, juniperState) = phone("Juniper")
        val (_, wrenOnJuniper) = friends(wren, juniper)
        server.online = false
        juniper.played(lantern, now)
        juniper.played(bell, now + 1)
        server.online = true
        server.sendDelays = mapOf(wrenOnJuniper.outBox to 1_000L)
        val sending = async { juniper.flush() }
        advanceTimeBy(500)
        juniper.listenPrivately(HuddleState.FOREVER)
        advanceTimeBy(Huddle.HOUR_MS)
        assertTrue(sending.await())
        assertEquals(listOf(lantern), wrenOnJuniper.told().map { (it as Message.Play).song })
        assertTrue(juniperState.now.outbox.isEmpty())
    }

    @Test
    fun `a now names the open Camp you are in, read as it goes, and none while you listen privately (cj1)`() = runTest {
        val camp = "Y2FtcC1vbmUtMTIzNDU2Nw"
        var open: String? = camp
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper", openCamp = { open })
        val (juniperOnWren, _) = friends(wren, juniper)
        val told = suspend { wren.state.first().live.getValue(juniperOnWren.id) }
        juniper.listening(NowState.PLAYING, 0, now + testScheduler.currentTime) { lantern to false }
        advanceTimeBy(Huddle.NOW_GAP_MS + 1)
        wren.sync()
        assertEquals(camp, told().openCamp)
        // Out of it (left, or Invite only now): the next now names none.
        open = null
        juniper.listening(NowState.PLAYING, 0, now + testScheduler.currentTime) { bell to false }
        advanceTimeBy(Huddle.NOW_GAP_MS + 1)
        wren.sync()
        assertNull(told().openCamp)
        // Listen privately: the stop it tells names none either.
        open = camp
        juniper.listening(NowState.PLAYING, 0, now + testScheduler.currentTime) { lantern to false }
        advanceTimeBy(Huddle.NOW_GAP_MS + 1)
        juniper.listenPrivately(now + Huddle.HOUR_MS)
        advanceTimeBy(Huddle.NOW_GAP_MS + 1)
        wren.sync()
        assertEquals(NowState.STOPPED, told().state)
        assertNull(told().openCamp)
    }

    @Test
    fun `a now names the open Camp only to a friend whose KJB can join it, never to one before 4_4 (ss1)`() = runTest {
        // Opus review (ss1): a 4.3 friend saw Join on the face of a friend in a 4.4 Camp and heard "Not now".
        val camp = "Y2FtcC1vbmUtMTIzNDU2Nw"
        val (wren, _) = phone("Wren")
        val (juniper, juniperState) = phone("Juniper", openCamp = { camp })
        val (juniperOnWren, _) = friends(wren, juniper)
        juniperState.change { it.copy(friends = it.friends.map { friend -> friend.copy(level = Messages.LYRICS_LEVEL) }) }
        juniper.listening(NowState.PLAYING, 0, now + testScheduler.currentTime) { lantern to false }
        advanceTimeBy(Huddle.NOW_GAP_MS + 1)
        wren.sync()
        val told = wren.state.first().live.getValue(juniperOnWren.id)
        assertEquals(NowState.PLAYING, told.state)
        assertNull(told.openCamp)
    }

    @Test
    fun `a friend's playing began and last played as their KJB tells, and last played is kept on the phone across a restart`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper", ahead = -4_000)
        val (juniperOnWren, _) = friends(wren, juniper)
        val began = now - 4_000 + testScheduler.currentTime
        juniper.listening(NowState.PLAYING, 0, began) { lantern to false }
        advanceTimeBy(Huddle.NOW_GAP_MS + 1)
        wren.sync()
        assertEquals("theirs, not when Wren's phone saw it", began, wren.state.first().playingSince[juniperOnWren.id])
        advanceTimeBy(60_000)
        val paused = now - 4_000 + testScheduler.currentTime
        juniper.listening(NowState.PAUSED, 60_000, paused) { lantern to false }
        advanceTimeBy(Huddle.NOW_GAP_MS + 1)
        wren.sync()
        assertEquals(paused, wrenState.now.friends.single().lastPlayed)
        // Stopped after the pause: it stays.
        juniper.listening(NowState.STOPPED, 60_000, now + testScheduler.currentTime) { lantern to false }
        advanceTimeBy(Huddle.NOW_GAP_MS + 1)
        wren.sync()
        assertEquals(paused, wrenState.now.friends.single().lastPlayed)
        // Wren's KJB starts again: nothing in memory, last played from huddle.json.
        val (opened, _) = phone(storage = wrenState)
        assertEquals(paused, opened.state.first().friends.single().lastPlayed)
        assertTrue(HuddleJson.encode(wrenState.now).contains("\"lastPlayed\":$paused"))
    }

    @Test
    fun `a friend whose clock is ahead keeps their place, their times taken as told, never cut to this phone's (Grok review, ho1)`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper", ahead = 5 * 60_000L)
        val (juniperOnWren, _) = friends(wren, juniper)
        val began = now + 5 * 60_000L + testScheduler.currentTime
        juniper.listening(NowState.PLAYING, 0, began) { lantern to false }
        advanceTimeBy(Huddle.NOW_GAP_MS + 1)
        wren.sync()
        assertEquals(began, wren.state.first().playingSince[juniperOnWren.id])
        // A minute on, their next song: the same place.
        advanceTimeBy(60_000)
        juniper.listening(NowState.PLAYING, 0, now + 5 * 60_000L + testScheduler.currentTime) { bell to false }
        advanceTimeBy(Huddle.NOW_GAP_MS + 1)
        wren.sync()
        assertEquals(began, wren.state.first().playingSince[juniperOnWren.id])
        // Paused, then a minute on stopped: the same last played.
        val paused = now + 5 * 60_000L + testScheduler.currentTime
        juniper.listening(NowState.PAUSED, 60_000, paused) { bell to false }
        advanceTimeBy(Huddle.NOW_GAP_MS + 1)
        wren.sync()
        advanceTimeBy(60_000)
        juniper.listening(NowState.STOPPED, 60_000, now + 5 * 60_000L + testScheduler.currentTime) { bell to false }
        advanceTimeBy(Huddle.NOW_GAP_MS + 1)
        wren.sync()
        assertEquals(paused, wrenState.now.friends.single().lastPlayed)
    }

    @Test
    fun `a friend on an older KJB starts playing when this phone first sees it, and last played when it last saw them play`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        val since = suspend { wren.state.first().playingSince[juniperOnWren.id] }
        // When they last played: as Wren's KJB holds it (in memory while they play), and in huddle.json (once they stop).
        val lastPlayed = suspend { wren.state.first().friends.single().lastPlayed }
        val kept = { wrenState.now.friends.single().lastPlayed }
        nowFromOlderKjb(wrenOnJuniper, NowState.PLAYING, lantern, 40_000)
        val first = now + testScheduler.currentTime
        wren.sync()
        assertEquals("when Wren's phone saw it, not when the song began", first, since())
        assertEquals("seen playing as the server got it", first, lastPlayed())
        assertNull("not written while they play", kept())
        // Their next song, and its heartbeat: still the same stretch; last seen playing moves on.
        advanceTimeBy(60_000)
        nowFromOlderKjb(wrenOnJuniper, NowState.PLAYING, bell, 0)
        wren.sync()
        advanceTimeBy(60_000)
        nowFromOlderKjb(wrenOnJuniper, NowState.PLAYING, bell, 60_000)
        val heartbeat = now + testScheduler.currentTime
        wren.sync()
        assertEquals(first, since())
        assertEquals(heartbeat, lastPlayed())
        assertNull("nor at a heartbeat: written once a stop", kept())
        // Paused: last seen playing stays the heartbeat, written now they stopped. Then playing again: a new stretch.
        advanceTimeBy(5_000)
        nowFromOlderKjb(wrenOnJuniper, NowState.PAUSED, bell, 65_000)
        wren.sync()
        assertEquals(heartbeat, lastPlayed())
        assertEquals(heartbeat, kept())
        advanceTimeBy(5_000)
        nowFromOlderKjb(wrenOnJuniper, NowState.PLAYING, bell, 65_000)
        val again = now + testScheduler.currentTime
        wren.sync()
        assertEquals(again, since())
        assertEquals(again, lastPlayed())
        assertEquals("the stop before, until this stretch stops", heartbeat, kept())
        // No word for two heartbeats and more (Wren's phone shows them not playing), then a now: a new stretch too.
        advanceTimeBy(3 * 60_000L)
        nowFromOlderKjb(wrenOnJuniper, NowState.PLAYING, lantern, 0)
        val later = now + testScheduler.currentTime
        wren.sync()
        assertEquals(later, since())
        assertTrue("in memory only, never in huddle.json", wrenState.now.playingSince.isEmpty())
        assertFalse(HuddleJson.encode(wren.state.first()).contains("playingSince"))
    }

    @Test
    fun `when a friend last played goes to huddle_json once they stop, a now let go too, and a restart while they play keeps the stop before`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (_, wrenOnJuniper) = friends(wren, juniper)
        val kept = { wrenState.now.friends.single().lastPlayed }
        nowFromOlderKjb(wrenOnJuniper, NowState.PLAYING, lantern, 0)
        val first = now + testScheduler.currentTime
        wren.sync()
        assertNull(kept())
        advanceTimeBy(30_000)
        nowFromOlderKjb(wrenOnJuniper, NowState.PAUSED, lantern, 30_000)
        wren.sync()
        assertEquals(first, kept())
        advanceTimeBy(30_000)
        nowFromOlderKjb(wrenOnJuniper, NowState.PLAYING, lantern, 30_000)
        val seen = now + testScheduler.currentTime
        wren.sync()
        assertEquals(seen, wren.state.first().friends.single().lastPlayed)
        assertEquals(first, kept())
        // KJB starts again while they play: the stop before, as written (Grok review 4).
        val (restarted, _) = phone(storage = wrenState)
        assertEquals(first, restarted.state.first().friends.single().lastPlayed)
        // No word from them for two heartbeats and more: Wren's phone shows them stopped, and writes it at its next read.
        advanceTimeBy(3 * 60_000L)
        juniper.played(bell, now + testScheduler.currentTime)
        wren.sync()
        assertEquals(seen, kept())
    }

    @Test
    fun `friends on an older KJB already playing when KJB opens start playing at the same moment for it`() = runTest {
        val (wren, _) = phone("Wren")
        val (kestrel, _) = phone("Kestrel")
        val (juniper, juniperState) = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        val (juniperOnKestrel, kestrelOnJuniper) = friends(kestrel, juniper)
        nowFromOlderKjb(juniperOnWren, NowState.PLAYING, lantern, 0)
        advanceTimeBy(30_000)
        nowFromOlderKjb(juniperOnKestrel, NowState.PLAYING, bell, 0)
        // Juniper's KJB opens: nothing in memory, both nows on the server, Wren's the older.
        val (opened, _) = phone(storage = juniperState)
        val seen = now + testScheduler.currentTime
        opened.sync()
        assertEquals(mapOf(wrenOnJuniper.id to seen, kestrelOnJuniper.id to seen), opened.state.first().playingSince)
    }

    @Test
    fun `a friend's now shows on the other phone in memory only, and a read of only nows asks no acknowledgement, one with a play asks one`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        juniper.listening(NowState.PLAYING, 30_000, now) { bell to true }
        advanceTimeBy(Huddle.NOW_GAP_MS + 1)
        juniper.played(bell, now)
        val acks = server.requests.count { it == "ack" }
        assertTrue(wren.sync())
        val live = wren.state.first().live
        assertEquals(setOf(juniperOnWren.id), live.keys)
        assertEquals("as of when the server got it", listOf(Message.Now("-", now + Huddle.NOW_GAP_MS, bell, NowState.PLAYING, 30_000, favourite = true, playingSince = now)), live.values.map { it.copy(id = "-") })
        assertTrue("in memory only, never in huddle.json", wrenState.now.live.isEmpty())
        assertFalse("never in huddle.json", HuddleJson.encode(wren.state.first()).contains("\"live\""))
        assertEquals("the play is kept as before", listOf(FriendPlay(juniperOnWren.id, now, bell)), wrenState.now.plays)
        assertEquals("a play is acknowledged, as the server keeps it until then (D12)", acks + 1, server.requests.count { it == "ack" })
        assertEquals(listOf(Kind.NOW), server.waiting(wrenOnJuniper.outBox).map { server.kinds[it.seq] })
        juniper.listening(NowState.PAUSED, 31_000, now + Huddle.NOW_GAP_MS) { bell to true }
        advanceTimeBy(Huddle.NOW_GAP_MS + 1)
        assertTrue(wren.sync())
        assertEquals("a now stays the newest: nothing to acknowledge", acks + 1, server.requests.count { it == "ack" })
        // A card still is acknowledged.
        juniper.send(wrenOnJuniper.id, song)
        advanceTimeBy(Huddle.UNDO_MS + 1)
        wren.sync()
        assertEquals(acks + 2, server.requests.count { it == "ack" })
    }

    @Test
    fun `a song that keeps playing 5 s brings friends its cover, read once, kept on their phone through its heartbeats, pause and stop, gone with a next song without one`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        val jpeg = byteArrayOf(-1, -40, -1, -32, 7, 7)
        var reads = 0
        // Juniper's newest now on the server: 10 KB with a cover, a kilobyte without.
        val covered = { HuddleCrypto.decode(server.waiting(wrenOnJuniper.outBox).single { server.kinds[it.seq] == Kind.NOW }.data)!!.size > 2 * 1024 }
        val coverOnWren = suspend { wren.state.first().live.getValue(juniperOnWren.id).cover?.jpeg }
        // Each state stands long enough for a song's cover to go.
        suspend fun tell(state: NowState, positionMs: Long, song: CardSong, cover: CoverFound<ByteArray>) {
            juniper.listening(state, positionMs, now + testScheduler.currentTime, { reads++; cover }) { song to false }
            advanceTimeBy(Huddle.NOW_GAP_MS + Huddle.COVER_AFTER_MS + 1)
            runCurrent()
            assertTrue(wren.sync())
        }
        tell(NowState.PLAYING, 0, lantern, CoverFound.Own(jpeg))
        assertTrue("the song kept playing brings its cover", covered())
        assertArrayEquals(jpeg, coverOnWren())
        tell(NowState.PLAYING, 60_000, lantern, CoverFound.Own(jpeg))
        assertFalse("a heartbeat carries none", covered())
        assertArrayEquals("Wren keeps it for the same song", jpeg, coverOnWren())
        tell(NowState.PAUSED, 70_000, lantern, CoverFound.Own(jpeg))
        assertFalse("nor a pause", covered())
        assertArrayEquals(jpeg, coverOnWren())
        tell(NowState.PLAYING, 70_000, lantern, CoverFound.Own(jpeg))
        assertFalse("nor a resume", covered())
        assertEquals("read once for the song", 1, reads)
        tell(NowState.PLAYING, 0, bell, CoverFound.NoArt)
        assertFalse("a song without a cover sends none", covered())
        assertNull("and the last song's goes", coverOnWren())
        tell(NowState.PLAYING, 60_000, bell, CoverFound.NoArt)
        assertEquals("a song without one is read once too", 2, reads)
        tell(NowState.PLAYING, 0, lantern, CoverFound.Own(jpeg))
        assertTrue("a song again after another brings it again", covered())
        tell(NowState.STOPPED, 80_000, lantern, CoverFound.Own(jpeg))
        assertFalse("nor a stop", covered())
        assertArrayEquals(jpeg, coverOnWren())
        tell(NowState.PLAYING, 0, lantern, CoverFound.Own(jpeg))
        assertTrue("playing again after a stop brings it again: the friend's KJB may have closed since", covered())
        assertEquals(4, reads)
    }

    @Test
    fun `a song skipped within 5 s goes to friends at once without its cover, and its cover is never read`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        val jpeg = byteArrayOf(-1, -40, -1, -32, 7, 7)
        var reads = 0
        val sends = { server.requests.count { it == "send" } }
        val covered = { HuddleCrypto.decode(server.waiting(wrenOnJuniper.outBox).single { server.kinds[it.seq] == Kind.NOW }.data)!!.size > 2 * 1024 }
        val before = sends()
        // Lantern, skipped to Bell a millisecond before 5 s, and Bell stopped as soon.
        for (song in listOf(lantern, bell)) {
            juniper.listening(NowState.PLAYING, 0, now + testScheduler.currentTime, { reads++; CoverFound.Own(jpeg) }) { song to false }
            advanceTimeBy(Huddle.NOW_GAP_MS + 1)
            runCurrent()
            assertFalse("${song.title} goes at once, without its cover", covered())
            assertTrue(wren.sync())
            assertEquals(song, wren.state.first().live.getValue(juniperOnWren.id).song)
            assertNull(wren.state.first().live.getValue(juniperOnWren.id).cover)
            advanceTimeBy(Huddle.COVER_AFTER_MS - Huddle.NOW_GAP_MS - 2)
            runCurrent()
            // A skip tells the stop and the next song in the same instant (SharedPlays): the next song's now goes.
            juniper.listening(NowState.STOPPED, Huddle.COVER_AFTER_MS - 1, now + testScheduler.currentTime) { song to false }
        }
        advanceTimeBy(Huddle.HOUR_MS)
        runCurrent()
        assertEquals("Lantern's, Bell's and the stop, and no now for a cover", before + 3, sends())
        assertFalse(covered())
        assertEquals("no cover read", 0, reads)
    }

    @Test
    fun `a song that keeps playing 5 s sends its cover then, with a now of its own, once`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        val jpeg = byteArrayOf(-1, -40, -1, -32, 7, 7)
        var reads = 0
        val sends = { server.requests.count { it == "send" } }
        val covered = { HuddleCrypto.decode(server.waiting(wrenOnJuniper.outBox).single { server.kinds[it.seq] == Kind.NOW }.data)!!.size > 2 * 1024 }
        val before = sends()
        juniper.listening(NowState.PLAYING, 30_000, now + testScheduler.currentTime, { reads++; CoverFound.Own(jpeg) }) { lantern to false }
        advanceTimeBy(Huddle.NOW_GAP_MS + 1)
        runCurrent()
        assertEquals(before + 1, sends())
        assertFalse("the song goes at once, without its cover", covered())
        advanceTimeBy(Huddle.COVER_AFTER_MS - 2)
        runCurrent()
        assertEquals("nothing more before the song kept playing 5 s", before + 1, sends())
        assertEquals(1, reads)
        advanceTimeBy(1)
        runCurrent()
        assertEquals("then a now of its own", before + 2, sends())
        assertTrue("with its cover", covered())
        assertTrue(wren.sync())
        val live = wren.state.first().live.getValue(juniperOnWren.id)
        assertEquals(lantern, live.song)
        assertArrayEquals(jpeg, live.cover?.jpeg)
        assertEquals("where the song is 5 s on", 35_000L, live.positionMs)

        // Its heartbeat a minute on carries none, and no cover goes again.
        advanceTimeBy(60_000)
        juniper.listening(NowState.PLAYING, 95_000, now + testScheduler.currentTime, { reads++; CoverFound.Own(jpeg) }) { lantern to false }
        advanceTimeBy(Huddle.HOUR_MS)
        runCurrent()
        assertEquals("the heartbeat only", before + 3, sends())
        assertFalse(covered())
        assertEquals("read once", 1, reads)
        assertTrue(wren.sync())
        assertArrayEquals("Wren keeps it for the same song", jpeg, wren.state.first().live.getValue(juniperOnWren.id).cover?.jpeg)
    }

    @Test
    fun `a pause within 5 s holds the cover back while paused, and the song playing on 5 s from its resume sends it`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        val jpeg = byteArrayOf(-1, -40, -1, -32, 7, 7)
        var reads = 0
        val sends = { server.requests.count { it == "send" } }
        val covered = { HuddleCrypto.decode(server.waiting(wrenOnJuniper.outBox).single { server.kinds[it.seq] == Kind.NOW }.data)!!.size > 2 * 1024 }
        val before = sends()
        juniper.listening(NowState.PLAYING, 0, now + testScheduler.currentTime, { reads++; CoverFound.Own(jpeg) }) { lantern to false }
        advanceTimeBy(3_000)
        juniper.listening(NowState.PAUSED, 3_000, now + testScheduler.currentTime, { reads++; CoverFound.Own(jpeg) }) { lantern to false }
        advanceTimeBy(Huddle.HOUR_MS)
        runCurrent()
        assertEquals("the play and the pause", before + 2, sends())
        assertFalse(covered())
        assertEquals("not read while paused", 0, reads)

        juniper.listening(NowState.PLAYING, 3_000, now + testScheduler.currentTime, { reads++; CoverFound.Own(jpeg) }) { lantern to false }
        advanceTimeBy(Huddle.NOW_GAP_MS + Huddle.COVER_AFTER_MS - 1)
        runCurrent()
        assertEquals("the resume goes at once, without it", before + 3, sends())
        assertFalse(covered())
        advanceTimeBy(1)
        runCurrent()
        assertEquals(before + 4, sends())
        assertTrue("5 s on from the resume, its cover", covered())
        assertEquals(1, reads)
        assertTrue(wren.sync())
        assertArrayEquals(jpeg, wren.state.first().live.getValue(juniperOnWren.id).cover?.jpeg)
        assertEquals(8_000L, wren.state.first().live.getValue(juniperOnWren.id).positionMs)
    }

    @Test
    fun `a now told as the song's cover is read takes it along in place of the cover's own now`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        val jpeg = byteArrayOf(-1, -40, -1, -32, 7, 7)
        var reads = 0
        val sends = { server.requests.count { it == "send" } }
        val covered = { HuddleCrypto.decode(server.waiting(wrenOnJuniper.outBox).single { server.kinds[it.seq] == Kind.NOW }.data)!!.size > 2 * 1024 }
        val before = sends()
        juniper.listening(NowState.PLAYING, 0, now + testScheduler.currentTime, { reads++; CoverFound.Own(jpeg) }) { lantern to false }
        advanceTimeBy(Huddle.NOW_GAP_MS + 1)
        runCurrent()
        assertFalse(covered())
        // A seek just after the song's 5 s, while the cover's own now waits its half second.
        advanceTimeBy(Huddle.COVER_AFTER_MS - Huddle.NOW_GAP_MS + 100)
        juniper.listening(NowState.PLAYING, 40_000, now + testScheduler.currentTime, { reads++; CoverFound.Own(jpeg) }) { lantern to false }
        advanceTimeBy(Huddle.HOUR_MS)
        runCurrent()
        assertEquals("the play and the seek", before + 2, sends())
        assertTrue("the seek carries the cover", covered())
        assertEquals(1, reads)
        assertTrue(wren.sync())
        assertEquals(40_000L, wren.state.first().live.getValue(juniperOnWren.id).positionMs)
        assertArrayEquals(jpeg, wren.state.first().live.getValue(juniperOnWren.id).cover?.jpeg)
    }

    @Test
    fun `a cover not read within 300 ms of the song's 5 s sends no now of its own, and rides the song's next heartbeat`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        val jpeg = byteArrayOf(-1, -40, -1, -32, 7, 7)
        var reads = 0
        val sends = { server.requests.count { it == "send" } }
        val covered = { HuddleCrypto.decode(server.waiting(wrenOnJuniper.outBox).single { server.kinds[it.seq] == Kind.NOW }.data)!!.size > 2 * 1024 }
        val before = sends()
        juniper.listening(NowState.PLAYING, 0, now + testScheduler.currentTime, {
            reads++
            delay(1_000)
            CoverFound.Own(jpeg)
        }) { lantern to false }
        advanceTimeBy(Huddle.NOW_GAP_MS + 1)
        runCurrent()
        assertEquals(before + 1, sends())
        assertFalse("gone without it", covered())
        assertTrue(wren.sync())
        assertEquals(lantern, wren.state.first().live.getValue(juniperOnWren.id).song)
        assertNull(wren.state.first().live.getValue(juniperOnWren.id).cover)
        // Read at the song's 5 s, taking a second.
        advanceTimeBy(Huddle.COVER_AFTER_MS + Huddle.COVER_WAIT_MS + Huddle.NOW_GAP_MS)
        runCurrent()
        assertEquals("no now of its own for a cover read late", before + 1, sends())
        assertEquals(1, reads)

        // The song's heartbeat a minute on carries it, once.
        advanceTimeBy(60_000)
        juniper.listening(NowState.PLAYING, 60_000, now + testScheduler.currentTime, { reads++; CoverFound.Own(jpeg) }) { lantern to false }
        advanceTimeBy(Huddle.NOW_GAP_MS + 1)
        runCurrent()
        assertTrue("the heartbeat carries it", covered())
        assertTrue(wren.sync())
        assertArrayEquals(jpeg, wren.state.first().live.getValue(juniperOnWren.id).cover?.jpeg)
        juniper.listening(NowState.PLAYING, 120_000, now + testScheduler.currentTime, { reads++; CoverFound.Own(jpeg) }) { lantern to false }
        advanceTimeBy(Huddle.NOW_GAP_MS + Huddle.COVER_AFTER_MS + 1)
        runCurrent()
        assertFalse("the next one none", covered())
        assertEquals("read once", 1, reads)
    }

    @Test
    fun `a cover a friend did not get rides the song's next now that plays, once`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        val jpeg = byteArrayOf(-1, -40, -1, -32, 7, 7)
        var reads = 0
        val covered = { HuddleCrypto.decode(server.waiting(wrenOnJuniper.outBox).single { server.kinds[it.seq] == Kind.NOW }.data)!!.size > 2 * 1024 }
        juniper.listening(NowState.PLAYING, 0, now + testScheduler.currentTime, { reads++; CoverFound.Own(jpeg) }) { lantern to false }
        advanceTimeBy(Huddle.NOW_GAP_MS + 1)
        runCurrent()
        // The cover's own now and its tries get no answer.
        server.online = false
        advanceTimeBy(Huddle.COVER_AFTER_MS + 50_000)
        runCurrent()
        server.online = true
        assertFalse(covered())
        // The song's heartbeat, while the cover's own now waits for its next try.
        juniper.listening(NowState.PLAYING, 60_000, now + testScheduler.currentTime, { reads++; CoverFound.Own(jpeg) }) { lantern to false }
        advanceTimeBy(Huddle.NOW_GAP_MS + 1)
        runCurrent()
        assertTrue("the heartbeat carries it", covered())
        assertTrue(wren.sync())
        assertArrayEquals(jpeg, wren.state.first().live.getValue(juniperOnWren.id).cover?.jpeg)
        juniper.listening(NowState.PLAYING, 120_000, now + testScheduler.currentTime, { reads++; CoverFound.Own(jpeg) }) { lantern to false }
        advanceTimeBy(Huddle.NOW_GAP_MS + Huddle.COVER_AFTER_MS + 1)
        runCurrent()
        assertFalse("got: the next one none", covered())
        assertEquals("read once", 1, reads)
    }

    @Test
    fun `a cover read that throws or finds nothing now never holds back the song's nows, and is read again once the song keeps playing 5 s from its next now that plays`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        val jpeg = byteArrayOf(-1, -40, -1, -32, 7, 7)
        var reads = 0
        val covered = { HuddleCrypto.decode(server.waiting(wrenOnJuniper.outBox).single { server.kinds[it.seq] == Kind.NOW }.data)!!.size > 2 * 1024 }
        suspend fun tell(positionMs: Long, read: () -> CoverFound<ByteArray>?) {
            juniper.listening(NowState.PLAYING, positionMs, now + testScheduler.currentTime, { reads++; read() }) { lantern to false }
            advanceTimeBy(Huddle.NOW_GAP_MS + Huddle.COVER_AFTER_MS + 1)
            runCurrent()
            assertTrue(wren.sync())
        }
        tell(0) { throw IllegalStateException("a cover that would not read") }
        assertEquals("the song's first now went, without it", 0L, wren.state.first().live[juniperOnWren.id]?.positionMs)
        assertFalse(covered())
        assertEquals(1, reads)
        // Not read now (null), not a song without one (NoArt): read again 5 s on from the song's heartbeat, not with it.
        juniper.listening(NowState.PLAYING, 60_000, now + testScheduler.currentTime, { reads++; null }) { lantern to false }
        advanceTimeBy(Huddle.COVER_AFTER_MS - 1)
        runCurrent()
        assertEquals(1, reads)
        advanceTimeBy(Huddle.NOW_GAP_MS + 2)
        runCurrent()
        assertTrue(wren.sync())
        assertEquals("its heartbeat went", 60_000L, wren.state.first().live[juniperOnWren.id]?.positionMs)
        assertFalse(covered())
        assertEquals("and the cover was read again", 2, reads)
        tell(120_000) { CoverFound.Own(jpeg) }
        assertTrue("read again and found, its own now carries it", covered())
        assertArrayEquals(jpeg, wren.state.first().live.getValue(juniperOnWren.id).cover?.jpeg)
        assertEquals(3, reads)
    }

    @Test
    fun `a now told meanwhile leaves a now still reading its song to start no cover read, so the newer song's cover goes once`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (_, wrenOnJuniper) = friends(wren, juniper)
        val jpeg = byteArrayOf(-1, -40, -1, -32, 7, 7)
        var reads = 0
        val covered = { HuddleCrypto.decode(server.waiting(wrenOnJuniper.outBox).single { server.kinds[it.seq] == Kind.NOW }.data)!!.size > 2 * 1024 }
        // Lantern's song read waits (the library still being read) while Bell starts, its now goes, and its cover 5 s on.
        val library = CompletableDeferred<Unit>()
        juniper.listening(NowState.PLAYING, 0, now, { reads++; CoverFound.Own(jpeg) }) {
            library.await()
            lantern to false
        }
        advanceTimeBy(Huddle.NOW_GAP_MS + 1)
        runCurrent()
        juniper.listening(NowState.PLAYING, 0, now + testScheduler.currentTime, { reads++; CoverFound.Own(jpeg) }) { bell to false }
        advanceTimeBy(Huddle.NOW_GAP_MS + Huddle.COVER_AFTER_MS + 1)
        runCurrent()
        assertTrue(covered())
        library.complete(Unit)
        advanceTimeBy(Huddle.COVER_AFTER_MS + Huddle.COVER_WAIT_MS + 1)
        runCurrent()
        assertEquals("Lantern's now, told before, starts no read", 1, reads)

        juniper.listening(NowState.PLAYING, 60_000, now + testScheduler.currentTime, { reads++; CoverFound.Own(jpeg) }) { bell to false }
        advanceTimeBy(Huddle.NOW_GAP_MS + Huddle.COVER_AFTER_MS + 1)
        runCurrent()
        assertFalse("Bell's heartbeat carries none", covered())
        assertEquals(1, reads)
    }

    @Test
    fun `a now, a card and its Undo go while a read is held, never after it`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, _) = friends(wren, juniper)
        val front = wren.syncWhileInFront()
        runCurrent()
        wren.listening(NowState.PLAYING, 0, now) { lantern to false }
        advanceTimeBy(Huddle.NOW_GAP_MS)
        runCurrent()
        assertEquals(listOf(Kind.NOW), server.waiting(juniperOnWren.outBox).map { server.kinds[it.seq] })
        val id = wren.send(juniperOnWren.id, song)!!
        val asked = testScheduler.currentTime
        assertTrue(wren.unsend(id))
        assertEquals("Undo never waits for a held read", asked, testScheduler.currentTime)
        wren.send(juniperOnWren.id, song)
        advanceTimeBy(Huddle.UNDO_MS + 1)
        runCurrent()
        assertEquals(listOf(Kind.NOW, Kind.CARD), server.waiting(juniperOnWren.outBox).map { server.kinds[it.seq] })
        front.cancel()
    }

    @Test
    fun `a sync step without an answer never keeps the others from running`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        link(wren)
        juniper.send(wrenOnJuniper.id, song)
        advanceTimeBy(Huddle.UNDO_MS + 1)
        // The invite waiting gets no answer: the card from Juniper still arrives.
        server.silent = setOf("inviteStatus")
        assertFalse(wren.sync())
        assertEquals(listOf(song), wren.cards().map { it.card })
        // Wren's own card gets no answer: Juniper's next one still arrives, and Wren's waits to go.
        server.silent = emptySet()
        val next = Card(CardKind.SONG, listOf(bell))
        juniper.send(wrenOnJuniper.id, next)
        advanceTimeBy(Huddle.UNDO_MS + 1)
        server.silent = setOf("send")
        wren.send(juniperOnWren.id, song)
        advanceTimeBy(Huddle.UNDO_MS + 1)
        assertFalse(wren.sync())
        assertEquals(listOf(next, song), wren.cards().map { it.card })
        assertEquals(1, wrenState.now.outbox.size)
    }

    @Test
    fun `a sync without an answer is tried again after 30 s, 2 min and 10 min, then hourly, and at once when KJB is back in front`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        friends(wren, juniper)
        server.online = false
        val before = server.fetches
        val front = wren.syncWhileInFront()
        runCurrent()
        assertEquals(before + 1, server.fetches)
        for ((at, wait) in listOf(30_000L, 2 * 60_000L, 10 * 60_000L, Huddle.HOUR_MS).withIndex()) {
            advanceTimeBy(wait - 1)
            runCurrent()
            assertEquals("not before try ${at + 2}", before + 1 + at, server.fetches)
            advanceTimeBy(1)
            runCurrent()
            assertEquals("try ${at + 2}", before + 2 + at, server.fetches)
        }
        advanceTimeBy(Huddle.HOUR_MS)
        runCurrent()
        assertEquals("hourly from then on", before + 6, server.fetches)

        // KJB goes and comes back (the other profile, another app): it asks at once, and with an answer holds a read again.
        front.cancel()
        server.online = true
        val again = wren.syncWhileInFront()
        runCurrent()
        assertEquals(before + 7, server.fetches)
        advanceTimeBy(Huddle.WAIT_MS - 1)
        runCurrent()
        assertEquals(before + 7, server.fetches)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(before + 8, server.fetches)
        again.cancel()
    }

    @Test
    fun `a card that could not go is sent again after 30 s, 2 min and 10 min, without waiting for the next sync`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, _) = friends(wren, juniper)
        server.online = false
        val sends = server.requests.count { it == "send" }
        wren.send(juniperOnWren.id, song)
        advanceTimeBy(Huddle.UNDO_MS + 1)
        assertEquals(sends + 1, server.requests.count { it == "send" })
        advanceTimeBy(30_000)
        assertEquals(sends + 2, server.requests.count { it == "send" })
        server.online = true
        advanceTimeBy(2 * 60_000L - 1)
        assertTrue(server.waiting(juniperOnWren.outBox).isEmpty())
        advanceTimeBy(1)
        runCurrent()
        assertEquals(1, server.waiting(juniperOnWren.outBox).size)
        assertTrue(wrenState.now.outbox.isEmpty())
        advanceTimeBy(Huddle.HOUR_MS)
        assertEquals("sent once, then no more tries", sends + 3, server.requests.count { it == "send" })
    }

    @Test
    fun `a sync without an answer that took long waits its whole time again, from its end`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        friends(wren, juniper)
        server.online = false
        // The inbox keeps KJB waiting 20 s, then gives no answer: a server past its timeouts.
        server.slowMs = 20_000
        val before = server.fetches
        val front = wren.syncWhileInFront()
        runCurrent()
        assertEquals(before + 1, server.fetches)
        advanceTimeBy(20_000 + 30_000 - 1)
        runCurrent()
        assertEquals("30 s after the try ended, not after it began", before + 1, server.fetches)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(before + 2, server.fetches)
        front.cancel()
    }

    @Test
    fun `cards sent while the server does not answer share one set of next tries`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, _) = friends(wren, juniper)
        server.online = false
        wren.send(juniperOnWren.id, song)
        wren.send(juniperOnWren.id, Card(CardKind.SONG, listOf(bell)))
        advanceTimeBy(Huddle.UNDO_MS + 1)
        val sends = server.requests.count { it == "send" }
        advanceTimeBy(30_000)
        assertEquals("one next try for both, not one each", sends + 1, server.requests.count { it == "send" })
        server.online = true
        advanceTimeBy(2 * 60_000L)
        runCurrent()
        assertTrue(wrenState.now.outbox.isEmpty())
        assertEquals(2, server.waiting(juniperOnWren.outBox).size)
    }

    @Test
    fun `a card that joins another card's tries late gets a full set of its own after them`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, _) = friends(wren, juniper)
        server.online = false
        // The first card's tries come at 35 s, 155 s and 755 s; the second gets no answer at 550 s and joins them.
        wren.send(juniperOnWren.id, song)
        advanceTimeBy(545_000)
        wren.send(juniperOnWren.id, Card(CardKind.SONG, listOf(bell)))
        advanceTimeBy(760_000 - testScheduler.currentTime)
        assertEquals(2, wrenState.now.outbox.size)
        server.online = true
        // The tries start over for the second card: 30 s after the last one.
        advanceTimeBy(30_000)
        runCurrent()
        assertTrue(wrenState.now.outbox.isEmpty())
        assertEquals(2, server.waiting(juniperOnWren.outBox).size)
    }

    @Test
    fun `an inbox kept but not acknowledged is a sync without an answer, and the next acknowledges it`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        juniper.send(wrenOnJuniper.id, song)
        advanceTimeBy(Huddle.UNDO_MS + 1)
        server.silent = setOf("ack")
        assertFalse(wren.sync())
        assertEquals(listOf(song), wren.cards().map { it.card })
        assertEquals(1, server.waiting(juniperOnWren.inBox).size)
        server.silent = emptySet()
        assertTrue(wren.sync())
        assertTrue(server.waiting(juniperOnWren.inBox).isEmpty())
        assertEquals("the card came once", listOf(song), wren.cards().map { it.card })
    }

    @Test
    fun `a box whose key does not read is let go as one that does not open, so a held read is not answered at once for ever`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        wrenState.change { state -> state.copy(friends = state.friends.map { it.copy(inKey = "not a key") }) }
        juniper.send(wrenOnJuniper.id, song)
        advanceTimeBy(Huddle.UNDO_MS + 1)
        repeat(Huddle.NOT_OPENED_RETRIES + 1) { assertTrue(wren.sync(Huddle.WAIT_MS)) }
        assertTrue("let go after its reads", server.waiting(juniperOnWren.inBox).isEmpty())
        val before = server.fetches
        val front = wren.syncWhileInFront()
        advanceTimeBy(Huddle.WAIT_MS - 1)
        runCurrent()
        assertEquals("the next read is held its whole wait", before + 1, server.fetches)
        front.cancel()
    }

    @Test
    fun `a message that does not open is read again 3 times, unacknowledged, then goes, each time with a reason code only`() = runTest {
        val logged = ArrayList<String>()
        val (wren, wrenState) = phone("Wren", log = { logged += it })
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        // Something that does not open waits first (another key), then a card that does.
        server.replay(juniperOnWren.inBox, HuddleCrypto.encode(ByteArray(120) { 7 }))
        juniper.send(wrenOnJuniper.id, song)
        advanceTimeBy(Huddle.UNDO_MS + 1)
        repeat(Huddle.NOT_OPENED_RETRIES) { read ->
            assertTrue(wren.sync())
            assertEquals("read ${read + 1}: neither is acknowledged", 2, server.waiting(juniperOnWren.inBox).size)
        }
        assertEquals(listOf(song), wren.cards().map { it.card })
        assertTrue(wren.sync())
        assertTrue("the last read acknowledges both", server.waiting(juniperOnWren.inBox).isEmpty())
        assertEquals("the card came once", listOf(song), wren.cards().map { it.card })
        assertEquals(
            List(Huddle.NOT_OPENED_RETRIES) { "huddle: inbox kept 1 that did not open, to read again (not_opened)" } + "huddle: inbox dropped 1 that did not open (not_opened)",
            logged.filter { "not_opened" in it },
        )
        // One that does not open after a card: the card is acknowledged, the other waits, its count started over.
        val next = Card(CardKind.SONG, listOf(bell))
        juniper.send(wrenOnJuniper.id, next)
        advanceTimeBy(Huddle.UNDO_MS + 1)
        server.replay(juniperOnWren.inBox, HuddleCrypto.encode(ByteArray(120) { 9 }))
        assertTrue(wren.sync())
        assertEquals(listOf(next, song), wren.cards().map { it.card })
        assertEquals(1, server.waiting(juniperOnWren.inBox).size)
        assertEquals(1, wrenState.now.friends.single().notOpenedReads)
        val secret = listOf("Wren", "Juniper", lantern.title, bell.title, juniperOnWren.id, juniperOnWren.inBox, juniperOnWren.outBox)
        assertTrue(logged.none { line -> secret.any { it in line } })
    }

    @Test
    fun `a message that cannot be read counts as one that does not open, and the others in the box and other friends' are read`() = runTest {
        val logged = ArrayList<String>()
        val unread = Card(CardKind.SONG, listOf(bell))
        val (wren, wrenState) = phone("Wren", log = { logged += it }, decode = { bytes -> Messages.decode(bytes).also { if ((it as? Message.Share)?.card == unread) throw NumberFormatException(bell.title) } })
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        val (rook, rookState) = phone("Rook")
        rook.accept(rook.parse(link(wren))!!)
        assertTrue(wren.sync())
        val after = Card(CardKind.ALBUM, listOf(lantern, bell), name = "Harbour Glass")
        for (card in listOf(song, unread, after)) juniper.send(wrenOnJuniper.id, card)
        rook.send(rookState.now.friends.single().id, song)
        advanceTimeBy(Huddle.UNDO_MS + 1)
        repeat(Huddle.NOT_OPENED_RETRIES) { read ->
            assertTrue(wren.sync())
            assertEquals("read ${read + 1}: it waits with the one after it", 2, server.waiting(juniperOnWren.inBox).size)
            assertEquals(3, wren.cards().size)
            assertEquals(setOf(song, after), wren.cards().map { it.card }.toSet())
        }
        assertTrue(wren.sync())
        assertTrue("then it goes", server.waiting(juniperOnWren.inBox).isEmpty())
        assertEquals("each card came once", 3, wren.cards().size)
        assertEquals(0, wrenState.now.friends.single { it.id == juniperOnWren.id }.notOpenedReads)
        assertTrue(logged.toString(), logged.none { bell.title in it })
    }

    @Test
    fun `a song file whose lyrics have a time that makes no number comes in with them, and so does what waited behind it`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        val handed = ArrayList<Message>()
        wren.plug { _, message -> handed += message }
        val file = SongFile("full:" + "a".repeat(64), "mp3", "b".repeat(22), host, 5_000_000, 5, now + 1_000_000)
        val lyrics = CardLyrics("[00:01.000][0:\uD835\uDFCE]Made-up dawn\n[00:02.000]Made-up noon\n[00:03.000]Made-up dusk\n", LyricsStatus.SYNCED)
        val share = Messages.encode(Message.Share("m1", now, song.copy(file = file), lyrics))
        server.replay(juniperOnWren.inBox, HuddleCrypto.encode(HuddleCrypto.seal(HuddleCrypto.decode(wrenOnJuniper.outKey)!!, share, juniperOnWren.inBox.encodeToByteArray(), random)))
        juniper.send(wrenOnJuniper.id, Card(CardKind.SONG, listOf(bell)))
        advanceTimeBy(Huddle.UNDO_MS + 1)
        assertTrue(wren.sync())
        assertEquals(listOf(file, null), handed.map { (it as Message.Share).card.file })
        assertEquals("[00:01.000]Made-up dawn\n[00:02.000]Made-up noon\n[00:03.000]Made-up dusk\n", (handed.first() as Message.Share).lyrics?.lrc)
        assertTrue(server.waiting(juniperOnWren.inBox).isEmpty())
    }

    @Test
    fun `a read that finds none that does not open starts the count over, the inbox empty or not`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, _) = friends(wren, juniper)
        val (rook, rookState) = phone("Rook")
        rook.accept(rook.parse(link(wren))!!)
        assertTrue(wren.sync())
        val count = { wrenState.now.friends.single { it.id == juniperOnWren.id }.notOpenedReads }
        // One that does not open, then gone from the server unacknowledged (a play goes after 24 hours, a card after 30 days).
        server.replay(juniperOnWren.inBox, HuddleCrypto.encode(ByteArray(120) { 7 }))
        assertTrue(wren.sync())
        assertEquals(1, count())
        server.boxes.getValue(juniperOnWren.inBox).clear()
        rook.send(rookState.now.friends.single().id, song)
        advanceTimeBy(Huddle.UNDO_MS + 1)
        assertTrue(wren.sync())
        assertEquals("a read with only another friend's card", 0, count())

        server.replay(juniperOnWren.inBox, HuddleCrypto.encode(ByteArray(120) { 7 }))
        assertTrue(wren.sync())
        assertEquals(1, count())
        server.boxes.getValue(juniperOnWren.inBox).clear()
        assertTrue(wren.sync())
        assertEquals("a read with nothing at all", 0, count())
    }

    @Test
    fun `a message let go whose acknowledgement got no answer is let go again at the next read`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, _) = friends(wren, juniper)
        server.replay(juniperOnWren.inBox, HuddleCrypto.encode(ByteArray(120) { 7 }))
        repeat(Huddle.NOT_OPENED_RETRIES) { assertTrue(wren.sync()) }
        server.silent = setOf("ack")
        assertFalse(wren.sync())
        assertEquals(1, server.waiting(juniperOnWren.inBox).size)
        server.silent = emptySet()
        assertTrue(wren.sync())
        assertTrue("let go at once, not after 3 more reads", server.waiting(juniperOnWren.inBox).isEmpty())
        assertEquals(0, wrenState.now.friends.single().notOpenedReads)
    }

    @Test
    fun `a profile a full mailbox refused never makes a card send try again or say not sent (b2 council r1)`() = runTest {
        val logged = ArrayList<String>()
        val (wren, wrenState) = phone("Wren", log = { logged += it })
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, _) = friends(wren, juniper)
        server.refusing = setOf("send")
        assertTrue(wren.setPush("wake-wren"))
        assertTrue(wrenState.now.outbox.any { it.kind == Kind.PROFILE })
        wren.send(juniperOnWren.id, song)
        advanceTimeBy(Huddle.UNDO_MS + 1)
        runCurrent()
        val sends = server.requests.count { it == "send" }
        advanceTimeBy(60 * 60_000L)
        assertEquals("no retries", sends, server.requests.count { it == "send" })
        assertTrue(logged.toString(), logged.none { "not sent" in it })
    }

    @Test
    fun `a sync step without an answer is logged with a reason code, never a name, an id or a title`() = runTest {
        val logged = ArrayList<String>()
        val (wren, wrenState) = phone("Wren", log = { logged += it })
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, _) = friends(wren, juniper)
        link(wren)
        server.online = false
        wren.send(juniperOnWren.id, song)
        advanceTimeBy(Huddle.UNDO_MS + 1)
        val front = wren.syncWhileInFront()
        runCurrent()
        front.cancel()
        assertTrue(logged.toString(), "huddle: invites not checked (no_answer)" in logged)
        assertTrue(logged.toString(), "huddle: outbox stopped (no_answer)" in logged)
        assertTrue(logged.toString(), "huddle: inbox not read (no_answer)" in logged)
        assertTrue(logged.toString(), "huddle: card not sent, next try in 30 s" in logged)
        assertTrue(logged.toString(), "huddle: sync failed 1 in a row, next try in 30 s" in logged)
        val secret = listOf("Wren", "Juniper", lantern.title, lantern.artist!!, juniperOnWren.id, juniperOnWren.inBox, juniperOnWren.outBox) + wrenState.now.invites.map { it.owner }
        assertTrue(logged.none { line -> secret.any { it in line } })
    }

    @Test
    fun `a card opened stays a card, and dismissed it is put away too`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        juniper.accept(juniper.parse(link(wren, song))!!)
        val id = juniper.cards().single().id
        assertTrue(juniper.opened(id))
        assertEquals(true to false, juniper.cards().single().let { it.opened to it.dismissed })
        assertTrue(juniper.opened(id, dismissed = true))
        assertEquals(true to true, juniper.cards().single().let { it.opened to it.dismissed })
    }

    @Test
    fun `a card held for a longer toast goes only once it ends, and Undo works until then`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, _) = friends(wren, juniper)
        val id = wren.send(juniperOnWren.id, song, holdMs = 3 * Huddle.UNDO_MS)!!
        advanceTimeBy(2 * Huddle.UNDO_MS)
        wren.flush()
        assertTrue("held while its toast shows", server.waiting(juniperOnWren.outBox).isEmpty())
        assertTrue(wren.unsend(id))
        wren.send(juniperOnWren.id, song, holdMs = 3 * Huddle.UNDO_MS)
        advanceTimeBy(3 * Huddle.UNDO_MS + 1)
        assertEquals(1, server.waiting(juniperOnWren.outBox).size)
        assertTrue(wrenState.now.outbox.isEmpty())
    }

    @Test
    fun `friends' plays stay on the phone a year, then go, while each friend's latest stays in huddle_json for now playing`() = runTest {
        // Changed on purpose (user 2026-11-23, item 55): a year, in the history, where it was 30 days in huddle.json.
        assertEquals(365 * 24 * Huddle.HOUR_MS, Huddle.PLAYS_KEPT_MS)
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, _) = friends(wren, juniper)
        juniper.played(bell, now + testScheduler.currentTime - 1)
        juniper.played(lantern, now + testScheduler.currentTime)
        wren.sync()
        assertEquals(listOf(lantern, bell), wren.friendPlays(juniperOnWren.id, 0, 10).map { it.song })
        assertEquals("huddle.json keeps their latest only", listOf(lantern), wrenState.now.plays.map { it.song })
        advanceTimeBy(Huddle.PLAYS_KEPT_MS - 1)
        wren.sync()
        assertEquals("still there on its 365th day", 2, wren.friendPlays(juniperOnWren.id, 0, 10).size)
        advanceTimeBy(1)
        wren.sync()
        assertEquals(listOf(lantern), wren.friendPlays(juniperOnWren.id, 0, 10).map { it.song })
        advanceTimeBy(1)
        wren.sync()
        assertTrue(wren.friendPlays(juniperOnWren.id, 0, 10).isEmpty())
        assertTrue(wrenState.now.plays.isEmpty())
    }

    @Test
    fun `cards stay on the phone for good, both ways`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        juniper.send(wrenOnJuniper.id, song)
        advanceTimeBy(Huddle.UNDO_MS + 1)
        wren.sync()
        repeat(101) { wren.send(juniperOnWren.id, Card(CardKind.SONG, listOf(bell), note = "song $it")) }
        advanceTimeBy(Huddle.UNDO_MS + 1)
        juniper.sync()
        advanceTimeBy(5 * 365 * 24 * Huddle.HOUR_MS)
        wren.sync()
        juniper.sync()
        assertEquals(listOf(song), wren.cards().map { it.card })
        assertEquals(101, juniper.received(0, 200)!!.size)
        assertEquals("all 101 sent and the one received", 102, wren.thread(juniperOnWren.id, 0, 200).size)
    }

    @Test
    fun `friends' plays reach Suggestions the oldest first, from the time asked`() = runTest {
        val plays = listOf(FriendPlay("f1", now - 100, bell, favourite = true), FriendPlay("f2", now - 200, lantern), FriendPlay("f1", now - 300, lantern))
        // Changed on purpose: the plays come from the history, here as huddle.json kept them before and moved once; and
        // (HY2) only friends still here reach Suggestions, so the state names them.
        val (wren, _) = phone(storage = MemoryHuddle(HuddleState(name = "Wren", friends = friendsOf("f1", "f2"), plays = plays)))
        assertEquals(
            listOf(
                SuggestionsPlay("f2", lantern.title, lantern.artist, lantern.album, lantern.durationMs, now - 200),
                SuggestionsPlay("f1", bell.title, bell.artist, bell.album, bell.durationMs, now - 100, favourite = true),
            ),
            HuddleFriends(wren).since(now - 200),
        )
        val (rook, _) = phone(storage = MemoryHuddle(HuddleState(name = "Rook", friends = friendsOf("f1"), plays = listOf(FriendPlay("f1", now, bell.copy(durationMs = 0))))))
        assertEquals(null, HuddleFriends(rook).since(0).single().durationMs)
        assertTrue(HuddleFriends(phone("Kea").first).since(0).isEmpty())
    }

    @Test
    fun `Suggestions get the same friends' plays from the history as from huddle_json before, ties in the same order`() = runTest {
        val songs = listOf(bell, lantern, bell.copy(artist = null), lantern.copy(album = null, durationMs = 0))
        // Newest first, as huddle.json kept them; some share a time (a friend's clock ahead, kept as from now).
        val plays = (0 until 300).map { FriendPlay("f${it % 3}", now - (it / 2) * 1_000L, songs[it % songs.size], favourite = it % 7 == 0) }.distinct()
        val from = now - 120 * 1_000L
        // What HuddleFriends gave over huddle.json before the history.
        val before = plays.filter { it.at >= from }.sortedBy { it.at }.map { play ->
            SuggestionsPlay(play.friend, play.song.title, play.song.artist, play.song.album, play.song.durationMs.takeIf { it > 0 }, play.at, play.favourite)
        }
        val (wren, _) = phone(storage = MemoryHuddle(HuddleState(name = "Wren", friends = friendsOf("f0", "f1", "f2"), plays = plays)))
        assertEquals(before, HuddleFriends(wren).since(from))
    }

    @Test
    fun `cards and plays huddle_json kept before the history move there once, nothing lost, and a second run adds nothing`() = runTest {
        val opened = Received("m1", "f1", 30, song, opened = true, dismissed = true)
        val inbox = listOf(opened, Received("m2", "f2", 20, Card(CardKind.ALBUM, listOf(bell, lantern), name = "Harbour Glass")), Received("m3", "f1", 10, song))
        val plays = (1..5_000L).map { FriendPlay(if (it % 2 == 0L) "f1" else "f2", now - it * 60_000, if (it % 3 == 0L) bell else lantern, favourite = it % 5 == 0L) }
        val storage = MemoryHuddle(HuddleState(name = "Wren", inbox = inbox, plays = plays))
        val history = history()
        val (wren, wrenState) = phone(storage = storage, history = history)
        assertEquals(inbox, wren.cards())
        assertEquals(plays.filter { it.friend == "f1" }, wren.friendPlays("f1", 0, 5_000))
        assertEquals(plays.filter { it.friend == "f2" }, wren.friendPlays("f2", 0, 5_000))
        assertTrue("the cards left huddle.json", wrenState.now.inbox.isEmpty())
        assertEquals("each friend's latest stays", setOf(plays[0], plays[1]), wrenState.now.plays.toSet())
        // KJB again (a new run over the same files), and a run whose huddle.json write was lost after the history's.
        val (again, _) = phone(storage = storage, history = history)
        assertEquals(inbox, again.cards())
        // (HY2) Suggestions read friends still here: this state names them.
        val (lost, _) = phone(storage = MemoryHuddle(HuddleState(name = "Wren", friends = friendsOf("f1", "f2"), inbox = inbox, plays = plays)), history = history)
        assertEquals(inbox, lost.cards())
        assertEquals(2_500, lost.friendPlays("f1", 0, 10_000).size)
        assertEquals(plays.size, HuddleFriends(lost).since(0).size)
    }

    @Test
    fun `plays read whose history write fails are not acknowledged and stay on the server, then are kept and acknowledged at the next sync`() = runTest {
        val wrenHistory = history()
        val (wren, _) = phone("Wren", history = wrenHistory)
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        juniper.played(bell, now)
        juniper.played(lantern, now + 1)
        val acks = server.requests.count { it == "ack" }
        val plays = { server.waiting(wrenOnJuniper.outBox).count { server.kinds[it.seq] == Kind.PLAY } }
        wrenHistory.failing = true
        assertFalse(wren.sync())
        assertEquals("a play not kept is not acknowledged", acks, server.requests.count { it == "ack" })
        assertEquals("so the server keeps both, whatever after the read asked (D12)", 2, plays())
        wrenHistory.failing = false
        assertTrue(wren.sync())
        assertEquals(setOf(bell, lantern), wren.friendPlays(juniperOnWren.id, 0, 10).map { it.song }.toSet())
        assertEquals(acks + 1, server.requests.count { it == "ack" })
        assertEquals(0, plays())
    }

    @Test
    fun `while the history cannot be written, huddle_json keeps its cards and plays as they were, and they move once it can`() = runTest {
        val inbox = listOf(Received("m1", "f1", 30, song))
        val plays = listOf(FriendPlay("f1", now - 10, bell), FriendPlay("f1", now - 20, lantern))
        val history = history().apply { failing = true }
        val (wren, wrenState) = phone(storage = MemoryHuddle(HuddleState(name = "Wren", inbox = inbox, plays = plays)), history = history)
        assertNull("a history that cannot be read is told apart from none", wren.received(0, 100))
        assertEquals(inbox, wrenState.now.inbox)
        assertEquals(plays, wrenState.now.plays)
        history.failing = false
        assertEquals(inbox, wren.cards())
        assertEquals(plays, wren.friendPlays("f1", 0, 10))
        assertTrue(wrenState.now.inbox.isEmpty())
        assertEquals(listOf(plays[0]), wrenState.now.plays)
    }

    @Test
    fun `a card you send is kept as yours once it is posted, and one that never got there as not delivered`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, _) = friends(wren, juniper)
        val sentAt = now + testScheduler.currentTime
        val id = wren.send(juniperOnWren.id, song)!!
        assertTrue("not before it goes", wren.thread(juniperOnWren.id, 0, 10).isEmpty())
        advanceTimeBy(Huddle.UNDO_MS + 1)
        assertEquals(listOf(Sent(id, juniperOnWren.id, sentAt, song)), wren.thread(juniperOnWren.id, 0, 10))
        assertEquals(Sent(id, juniperOnWren.id, sentAt, song), wren.card(id))
        assertTrue("your own cards are not in Sent to you", wren.cards().isEmpty())

        server.online = false
        val lost = wren.send(juniperOnWren.id, Card(CardKind.SONG, listOf(bell)))!!
        advanceTimeBy(Huddle.UNDO_MS + 1)
        assertEquals("waiting to go: not kept yet", 1, wren.thread(juniperOnWren.id, 0, 10).size)
        advanceTimeBy(30 * 24 * Huddle.HOUR_MS)
        server.online = true
        wren.flush()
        val kept = wren.card(lost) as Sent
        assertFalse(kept.delivered)
        assertEquals(listOf(lost, id), wren.thread(juniperOnWren.id, 0, 10).map { it.id })
    }

    @Test
    fun `a card taken back with Undo never reaches the history, and the card that came with an invite is the friend's`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper, song)
        assertEquals("the invite's card, as Juniper got it", listOf(song), juniper.thread(wrenOnJuniper.id, 0, 10).map { it.card })
        assertEquals("and as Wren sent it", listOf(Sent::class), wren.thread(juniperOnWren.id, 0, 10).map { it::class })
        val id = wren.send(juniperOnWren.id, Card(CardKind.SONG, listOf(bell)))!!
        assertTrue(wren.unsend(id))
        advanceTimeBy(Huddle.UNDO_MS + 1)
        wren.flush()
        assertNull(wren.card(id))
        assertEquals(1, wren.thread(juniperOnWren.id, 0, 10).size)
    }

    @Test
    fun `a thread holds both ways the newest first, in pages, and Sent to you every friend's cards`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (rook, _) = phone("Rook")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        val (wrenOnRook, _) = friends(rook, wren)
        val cards = (1..5).map { Card(CardKind.SONG, listOf(bell), note = "note $it") }
        juniper.send(wrenOnJuniper.id, cards[0])
        advanceTimeBy(Huddle.UNDO_MS + 1)
        wren.send(juniperOnWren.id, cards[1])
        advanceTimeBy(Huddle.UNDO_MS + 1)
        rook.send(wrenOnRook.id, cards[2])
        advanceTimeBy(Huddle.UNDO_MS + 1)
        juniper.send(wrenOnJuniper.id, cards[3])
        advanceTimeBy(Huddle.UNDO_MS + 1)
        wren.sync()
        assertEquals(listOf(cards[3], cards[1]), wren.thread(juniperOnWren.id, 0, 2).map { it.card })
        assertEquals(listOf(cards[0]), wren.thread(juniperOnWren.id, 2, 2).map { it.card })
        assertEquals(listOf(true, false, true), wren.thread(juniperOnWren.id, 0, 10).map { it is Received })
        assertEquals(listOf(cards[3], cards[2], cards[0]), wren.cards().map { it.card })
        assertEquals(listOf(cards[2]), wren.received(1, 1)!!.map { it.card })
    }

    @Test
    fun `the inbox shows the newest cards friends sent, and opening one marks it there`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (_, wrenOnJuniper) = friends(wren, juniper)
        assertTrue(wren.inbox.first().isEmpty())
        val written = wren.cardsWritten.value
        juniper.send(wrenOnJuniper.id, song)
        advanceTimeBy(Huddle.UNDO_MS + 1)
        wren.sync()
        assertTrue(wren.cardsWritten.value > written)
        val card = wren.inbox.first().single()
        assertFalse(card.opened)
        assertTrue(wren.opened(card.id))
        assertTrue(wren.inbox.first().single().opened)
    }

    @Test
    fun `a backup brings the history back on a new phone, each card and play once however often it is restored`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, _) = friends(wren, juniper, song)
        juniper.played(bell, now + testScheduler.currentTime)
        wren.send(juniperOnWren.id, Card(CardKind.SONG, listOf(lantern), note = "back at you"))
        advanceTimeBy(Huddle.UNDO_MS + 1)
        wren.sync()
        wrenState.change { it.copy(backupKey = HuddleBackup.newKey("correct horse".toCharArray(), random, rounds = 1_000)) }
        val section = wren.backupSection()!!
        val (newPhone, _) = phone()
        assertEquals(1, newPhone.restore(section, "correct horse".toCharArray())?.friends)
        assertEquals(1, newPhone.restore(section, "correct horse".toCharArray())?.friends)
        assertEquals(wren.thread(juniperOnWren.id, 0, 10), newPhone.thread(juniperOnWren.id, 0, 10))
        assertEquals(2, newPhone.thread(juniperOnWren.id, 0, 10).size)
        assertEquals(listOf(bell), newPhone.friendPlays(juniperOnWren.id, 0, 10).map { it.song })
    }

    @Test
    fun `a cancelled invite goes from the phone and the server, and its link no longer works`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val invite = juniper.parse(link(wren, song))!!
        server.online = false
        assertEquals("kept while the server cannot hear it", Cancelled.NoAnswer, wren.cancel(wrenState.now.invites.single().token))
        assertEquals(1, wrenState.now.invites.size)
        server.online = true
        assertEquals(Cancelled.Done, wren.cancel(wrenState.now.invites.single().token))
        assertTrue(wrenState.now.invites.isEmpty())
        assertTrue(server.invites.isEmpty())
        assertEquals(Accepted.Expired, juniper.accept(invite))
        assertEquals(Cancelled.NoAnswer, wren.cancel("no-such-invite"))
    }

    @Test
    fun `a backup opened with its passphrase brings the friends back on a new phone, and keeps the key for the next backups`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        friends(wren, juniper)
        wrenState.change { it.copy(backupKey = HuddleBackup.newKey("correct horse".toCharArray(), random, rounds = 1_000)) }
        val section = wren.backupSection()!!
        val (newPhone, newState) = phone()
        assertNull(newPhone.restore(section, "wrong horse".toCharArray()))
        assertTrue(newState.now.friends.isEmpty())
        assertEquals(1, newPhone.restore(section, "correct horse".toCharArray())?.friends)
        assertEquals(wrenState.now.friends, newState.now.friends)
        assertEquals("Wren", newState.now.name)
        assertEquals(wrenState.now.backupKey, newState.now.backupKey)
        assertNotNull("the next backup needs no typing", newPhone.backupSection())
        newPhone.send(newState.now.friends.single().id, song)
        advanceTimeBy(Huddle.UNDO_MS + 1)
        juniper.sync()
        assertEquals("the friend hears from the restored phone", listOf(song), juniper.cards().map { it.card })
    }

    @Test
    fun `a backup made without a passphrase brings the friends and the history back on a new phone, no passphrase asked, and the friend hears from it`() = runTest {
        // Changed on purpose (user 2026-11-23, item 60): before, a phone without a passphrase kept Huddle out of its backups.
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, _) = friends(wren, juniper, song)
        juniper.played(bell, now + testScheduler.currentTime)
        wren.sync()
        val section = wren.backupSection()
        assertNotNull("Huddle is always in the backup", section)
        assertFalse(HuddleBackup.locked(section!!))
        val (newPhone, newState) = phone()
        assertEquals(1, newPhone.restore(section, CharArray(0))?.friends)
        assertEquals(wrenState.now.friends, newState.now.friends)
        assertEquals("Wren", newState.now.name)
        assertNull("no passphrase came with it", newState.now.backupKey)
        assertEquals(wren.thread(juniperOnWren.id, 0, 10), newPhone.thread(juniperOnWren.id, 0, 10))
        assertEquals(listOf(bell), newPhone.friendPlays(juniperOnWren.id, 0, 10).map { it.song })
        val hello = Card(CardKind.SONG, listOf(bell), note = "from the new phone")
        newPhone.send(newState.now.friends.single().id, hello)
        advanceTimeBy(Huddle.UNDO_MS + 1)
        juniper.sync()
        // Beside the invite's card, sent at the same test time.
        assertEquals("the friend hears from the restored phone", setOf(song, hello), juniper.cards().map { it.card }.toSet())
    }

    @Test
    fun `a link whose key was swapped joins no slot, and nobody is added on either side`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, juniperState) = phone("Juniper")
        val real = juniper.parse(link(wren, song))!!
        val swapped = Invite(HuddleCrypto.keyPair(random).public, real.token, real.name, real.card)
        assertEquals(Accepted.Expired, juniper.accept(swapped))
        assertTrue(juniperState.now.friends.isEmpty())
        assertTrue(juniper.cards().isEmpty())
        assertTrue(wren.sync())
        assertEquals("the real invite still waits", 1, wrenState.now.invites.size)
        assertTrue(juniper.accept(real) is Accepted.Joined)
    }

    @Test
    fun `an accept whose answer was lost is sent again as it was, and both phones end as one friendship`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, juniperState) = phone("Juniper")
        val invite = juniper.parse(link(wren))!!
        server.lostAccepts = 1
        assertEquals(Accepted.NoAnswer, juniper.accept(invite))
        assertTrue(juniperState.now.friends.isEmpty())
        val joined = juniper.accept(invite) as Accepted.Joined
        assertTrue(wren.sync())
        val juniperOnWren = wrenState.now.friends.single()
        assertEquals(juniperOnWren.outBox, joined.friend.inBox)
        juniper.send(joined.friend.id, song)
        advanceTimeBy(Huddle.UNDO_MS + 1)
        wren.sync()
        assertEquals("the friendship works both ways", listOf(song), wren.cards().map { it.card })
        assertTrue("nothing of the join is left waiting", juniperState.now.joins.isEmpty())
    }

    @Test
    fun `an accept whose answer was lost, read by the inviter before it is sent again, still joins`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, juniperState) = phone("Juniper")
        val invite = juniper.parse(link(wren))!!
        server.lostAccepts = 1
        assertEquals(Accepted.NoAnswer, juniper.accept(invite))
        // Wren's KJB reads the accept and deletes the slot before Juniper tries again: the server no longer has it.
        assertTrue(wren.sync())
        assertTrue(server.invites.isEmpty())
        val joined = juniper.accept(invite) as Accepted.Joined
        assertEquals(wrenState.now.friends.single().outBox, joined.friend.inBox)
        juniper.send(joined.friend.id, song)
        advanceTimeBy(Huddle.UNDO_MS + 1)
        wren.sync()
        assertEquals(listOf(song), wren.cards().map { it.card })
        assertTrue(juniperState.now.joins.isEmpty())
    }

    @Test
    fun `an accept the phone could not write is sent again as it was`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val storage = MemoryHuddle(HuddleState(name = "Juniper"))
        val (juniper, _) = phone(storage = storage)
        val invite = juniper.parse(link(wren))!!
        val sent = server.requests.size
        storage.writable = false
        assertEquals(Accepted.NoAnswer, juniper.accept(invite))
        assertEquals("nothing is sent before the join is kept", sent, server.requests.size)
        storage.writable = true
        val joined = juniper.accept(invite) as Accepted.Joined
        wren.sync()
        assertEquals(wrenState.now.friends.single().outBox, joined.friend.inBox)
    }

    @Test
    fun `Joined names the card that came with the invite`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val joined = juniper.accept(juniper.parse(link(wren, song))!!) as Accepted.Joined
        assertEquals(juniper.cards().single().id, joined.received)
        val (rook, _) = phone("Rook")
        assertNull((rook.accept(rook.parse(link(wren))!!) as Accepted.Joined).received)
    }

    @Test
    fun `a card the server sends again after many plays is still dropped`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        juniper.send(wrenOnJuniper.id, song)
        advanceTimeBy(Huddle.UNDO_MS + 1)
        val data = server.waiting(juniperOnWren.inBox).single().data
        wren.sync()
        juniper.sharePlays(wrenOnJuniper.id, true)
        repeat(250) { juniper.played(bell, now + testScheduler.currentTime + it) }
        wren.sync()
        server.replay(juniperOnWren.inBox, data)
        wren.sync()
        assertEquals(1, wren.cards().size)
    }

    @Test
    fun `plays waiting to go are dropped once you listen privately or stop sharing with that friend`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, juniperState) = phone("Juniper")
        val (_, wrenOnJuniper) = friends(wren, juniper)
        juniper.sharePlays(wrenOnJuniper.id, true)
        server.online = false
        juniper.played(bell, now)
        juniper.listenPrivately(HuddleState.FOREVER)
        server.online = true
        juniper.sync()
        assertTrue(server.waiting(wrenOnJuniper.outBox).isEmpty())
        assertTrue(juniperState.now.outbox.isEmpty())

        juniper.listenPrivately(null)
        server.online = false
        juniper.played(lantern, now + 1)
        juniper.sharePlays(wrenOnJuniper.id, false)
        server.online = true
        juniper.sync()
        assertTrue(server.waiting(wrenOnJuniper.outBox).isEmpty())
    }

    @Test
    fun `a friend's play or card dated in the future is kept as from now`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper", ahead = 10 * 24 * Huddle.HOUR_MS)
        val (_, wrenOnJuniper) = friends(wren, juniper)
        juniper.sharePlays(wrenOnJuniper.id, true)
        juniper.played(bell, now + 10 * 24 * Huddle.HOUR_MS)
        juniper.send(wrenOnJuniper.id, song)
        advanceTimeBy(Huddle.UNDO_MS + 1)
        wren.sync()
        val today = now + testScheduler.currentTime
        assertTrue(wrenState.now.plays.single().at <= today)
        assertTrue(wren.cards().single().at <= today)
    }

    @Test
    fun `a backup passphrase is kept only as its key, and a short one is refused`() = runTest {
        val (wren, wrenState) = phone("Wren")
        assertFalse(wren.setPassphrase("short".toCharArray()))
        assertNull(wrenState.now.backupKey)
        assertTrue(wren.setPassphrase("correct horse".toCharArray()))
        val key = wrenState.now.backupKey!!
        assertEquals(HuddleBackup.ROUNDS, key.rounds)
        assertFalse(HuddleJson.encode(wrenState.now).contains("correct horse"))
    }

    @Test
    fun `of two plays read at once from a friend whose clock runs ahead, the later one is what they played last`() = runTest {
        val (wren, _) = phone("Wren", ahead = Huddle.HOUR_MS)
        val (juniper, juniperState) = phone("Juniper")
        friends(wren, juniper)
        val at = now + Huddle.HOUR_MS + testScheduler.currentTime
        wren.played(bell, at)
        wren.played(lantern, at + 1_000)
        assertTrue(juniper.sync())
        // Both are cut to Juniper's now: the one read last is the newer.
        assertEquals(lantern, juniperState.now.plays.single().song)
    }

    @Test
    fun `a card that went while the history could not be written stays on the phone, and is kept once it can, and arrives once`() = runTest {
        val history = history()
        val (wren, wrenState) = phone("Wren", history = history)
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, _) = friends(wren, juniper)
        history.failing = true
        val id = wren.send(juniperOnWren.id, song)!!
        advanceTimeBy(Huddle.UNDO_MS + 1)
        assertEquals("waits on the phone to be kept", listOf(id), wrenState.now.outbox.map { it.id })
        history.failing = false
        assertTrue(wren.flush())
        assertEquals(listOf(id), wren.thread(juniperOnWren.id, 0, 10).map { it.id })
        assertTrue("it went", (wren.card(id) as Sent).delivered)
        assertTrue(wrenState.now.outbox.isEmpty())
        assertTrue(juniper.sync())
        assertEquals("sent twice, one card", listOf(id), juniper.cards().map { it.id })
    }

    @Test
    fun `the card an invite brought waits with the friend in huddle_json while the history cannot be written, and moves there once it can`() = runTest {
        val (wren, _) = phone("Wren")
        val history = history().apply { failing = true }
        val (juniper, juniperState) = phone("Juniper", history = history)
        val accepted = juniper.accept(checkNotNull(juniper.parse(link(wren, song)))) as Accepted.Joined
        assertEquals(listOf(accepted.received), juniperState.now.inbox.map { it.id })
        assertEquals(listOf(accepted.friend.id), juniperState.now.inbox.map { it.friend })
        history.failing = false
        assertEquals(listOf(accepted.received), juniper.cards().map { it.id })
        assertTrue(juniperState.now.inbox.isEmpty())
    }

    @Test
    fun `the card your link carried is kept before the invite leaves the phone, and a friend that could not be written leaves no card behind`() = runTest {
        val history = history()
        val (wren, wrenState) = phone("Wren", history = history)
        val (juniper, _) = phone("Juniper")
        juniper.accept(checkNotNull(juniper.parse(link(wren, song))))
        history.failing = true
        wren.sync()
        assertTrue("the invite waits for the history", wrenState.now.friends.isEmpty())
        assertEquals(1, wrenState.now.invites.size)
        history.failing = false
        wrenState.writable = false
        wren.sync()
        assertTrue(wrenState.now.friends.isEmpty())
        assertTrue("no card for a friend who is not there", history.cards(0, 10).orEmpty().isEmpty())
        wrenState.writable = true
        wren.sync()
        val juniperOnWren = wrenState.now.friends.single()
        assertEquals(listOf(song), wren.thread(juniperOnWren.id, 0, 10).filterIsInstance<Sent>().map { it.card })
        assertEquals(1, history.cards(0, 10)?.size)
        assertTrue(wrenState.now.invites.isEmpty())
    }

    @Test
    fun `a friend is removed while plays_db cannot be written, and the history is there once it can be read`() = runTest {
        // Changed on purpose (user 2026-11-23, item 59): removing a friend no longer lets their history go, so it needs none of it.
        val history = history()
        val (wren, wrenState) = phone("Wren", history = history)
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, _) = friends(wren, juniper, song)
        history.failing = true
        assertTrue(wren.remove(juniperOnWren.id))
        assertTrue(wrenState.now.friends.isEmpty())
        assertEquals(listOf(juniperOnWren.id), wrenState.now.past.map { it.id })
        history.failing = false
        assertEquals(listOf(song), wren.thread(juniperOnWren.id, 0, 10).map { it.card })
    }

    @Test
    fun `a goodbye read while plays_db cannot be written is read again, and the friend is past with all they sent once it can`() = runTest {
        // Changed on purpose (user 2026-11-23, item 59): a goodbye keeps the history; what came with it is kept first.
        val history = history()
        val (wren, wrenState) = phone("Wren", history = history)
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper, song)
        advanceTimeBy(1_000)
        juniper.send(wrenOnJuniper.id, Card(CardKind.SONG, listOf(bell), note = "last one"))
        advanceTimeBy(Huddle.UNDO_MS + 1)
        assertTrue(juniper.remove(wrenOnJuniper.id))
        history.failing = true
        assertFalse(wren.sync())
        assertEquals("a friend until what came is kept", 1, wrenState.now.friends.size)
        history.failing = false
        assertTrue(wren.sync())
        assertTrue(wrenState.now.friends.isEmpty())
        assertEquals(listOf(juniperOnWren.id), wrenState.now.past.map { it.id })
        assertEquals(listOf("last one", "for the drive"), wren.thread(juniperOnWren.id, 0, 10).map { it.card.note })
    }

    @Test
    fun `a backup keeps past friends and their history, and a restore brings them back as past friends, never as friends again`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, _) = friends(wren, juniper, song)
        juniper.played(lantern, now + testScheduler.currentTime)
        wren.sync()
        wrenState.change { it.copy(backupKey = HuddleBackup.newKey("correct horse".toCharArray(), random, rounds = 1_000)) }
        // Made while they were friends.
        val older = wren.backupSection()!!
        assertTrue(wren.remove(juniperOnWren.id))
        val section = wren.backupSection()!!
        val (newPhone, newState) = phone()
        assertEquals(0, newPhone.restore(section, "correct horse".toCharArray())?.friends)
        assertEquals(listOf(juniperOnWren.id), newState.now.past.map { it.id })
        assertEquals(wrenState.now.past, newState.now.past)
        assertTrue(newState.now.friends.isEmpty())
        assertEquals(wren.thread(juniperOnWren.id, 0, 10), newPhone.thread(juniperOnWren.id, 0, 10))
        assertEquals(listOf(lantern), newPhone.friendPlays(juniperOnWren.id, 0, 10).map { it.song })
        assertEquals(1, wren.restore(older, "correct horse".toCharArray())?.friends)
        assertTrue("left on this phone, they stay left", wrenState.now.friends.isEmpty())
        assertEquals(listOf(juniperOnWren.id), wrenState.now.past.map { it.id })
    }

    @Test
    fun `a backup made without a passphrase keeps past friends and their history too, and a restore brings them back as past friends`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, _) = friends(wren, juniper, song)
        juniper.played(lantern, now + testScheduler.currentTime)
        wren.sync()
        // Made while they were friends.
        val older = wren.backupSection()!!
        assertTrue(wren.remove(juniperOnWren.id))
        val section = wren.backupSection()!!
        assertFalse(HuddleBackup.locked(section))
        val thread = wren.thread(juniperOnWren.id, 0, 10)
        assertTrue("the history kept on this phone", thread.isNotEmpty())
        val (newPhone, newState) = phone()
        assertEquals(0, newPhone.restore(section, CharArray(0))?.friends)
        assertEquals(wrenState.now.past, newState.now.past)
        assertTrue(newState.now.friends.isEmpty())
        assertEquals(thread, newPhone.thread(juniperOnWren.id, 0, 10))
        assertEquals(listOf(lantern), newPhone.friendPlays(juniperOnWren.id, 0, 10).map { it.song })
        assertEquals(1, wren.restore(older, CharArray(0))?.friends)
        assertTrue("left on this phone, they stay left", wrenState.now.friends.isEmpty())
        assertEquals(listOf(juniperOnWren.id), wrenState.now.past.map { it.id })
    }

    /** A made-up wake-up address, as Firebase's look; [n] makes another. */
    private fun push(n: Int = 1): String = "cXk$n:APA91b" + "Qx_7-z".repeat(25)

    private val campId = "Y2FtcC1vbmUtMTIzNDU2Nw"

    /** A Camp's state at its [seq]th change, playing [lantern]. */
    private fun campState(id: String, at: Long, seq: Long = 1): Message =
        Message.CampState(id, at, campId, seq, serverMs = at, positionMs = 1_000, playing = true, song = lantern, hash = "audio-mp3:" + "a1".repeat(32))

    @Test
    fun `a friend's Camp state is handed to every part plugged in, each one read, never kept nor acknowledged`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        val handed = ArrayList<Pair<String, Message>>()
        wren.plug { friend, message -> handed += friend.id to message }
        wren.plug { friend, message -> handed += "second:${friend.id}" to message }
        assertEquals(PostAnswer.POSTED, juniper.post(wrenOnJuniper.id) { id, at -> campState(id, at) })
        assertEquals(Kind.CAMP, server.kinds.values.last())
        val acks = server.requests.count { it == "ack" }
        assertTrue(wren.sync())
        assertEquals(listOf(juniperOnWren.id, "second:${juniperOnWren.id}"), handed.map { it.first })
        assertEquals(1L, (handed.first().second as Message.CampState).seq)
        assertEquals("a Camp's state asks no acknowledgement", acks, server.requests.count { it == "ack" })
        assertTrue("nor goes to the cards", wren.cards().isEmpty())
        // The newest state replaces the one waiting; read once in this run, the next read gets only a newer one.
        juniper.post(wrenOnJuniper.id) { id, at -> campState(id, at, seq = 2) }
        juniper.post(wrenOnJuniper.id) { id, at -> campState(id, at, seq = 3) }
        assertEquals(1, server.waiting(juniperOnWren.inBox).size)
        handed.clear()
        wren.sync()
        assertEquals(listOf(3L, 3L), handed.map { (it.second as Message.CampState).seq })
        handed.clear()
        wren.sync()
        assertTrue(handed.isEmpty())
    }

    @Test
    fun `a member's Camp reactions go as a Camp message, handed on as read, never kept, acknowledged or counted as seen`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        val handed = ArrayList<Message>()
        wren.plug { _, message -> handed += message }
        val react = { id: String, at: Long -> Message.CampReact(id, at, campId, listOf(CampReaction("cmVhY3Qtb25lLTEyMzQ1Ng", "🔥", at))) }
        assertEquals(PostAnswer.POSTED, juniper.post(wrenOnJuniper.id, make = react))
        assertEquals(Kind.CAMP, server.kinds.values.last())
        val acks = server.requests.count { it == "ack" }
        val seen = wrenState.now.friends.single().seen
        assertTrue(wren.sync())
        assertEquals(listOf("🔥"), handed.filterIsInstance<Message.CampReact>().single().reactions.map { it.emoji })
        assertEquals("nothing to acknowledge", acks, server.requests.count { it == "ack" })
        assertEquals("no id kept, so a burst never pushes a card's out", seen, wrenState.now.friends.single().seen)
        assertTrue(wren.cards().isEmpty())
        assertEquals(0, wrenState.now.friends.single { it.id == juniperOnWren.id }.notOpenedReads)
    }

    @Test
    fun `a Camp signal is handed on once and acknowledged, and a copy the server sends again is dropped`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        val handed = ArrayList<Message>()
        wren.plug { _, message -> handed += message }
        juniper.post(wrenOnJuniper.id) { id, at -> Message.CampSignal(id, at, campId, CampSignalType.ASK_SKIP, seq = 4) }
        assertEquals(Kind.SIGNAL, server.kinds.values.last())
        val sealed = server.waiting(juniperOnWren.inBox).single().data
        wren.sync()
        assertEquals(CampSignalType.ASK_SKIP, (handed.single() as Message.CampSignal).type)
        assertTrue("acknowledged, so the server lets it go", server.waiting(juniperOnWren.inBox).isEmpty())
        server.replay(juniperOnWren.inBox, sealed)
        wren.sync()
        assertEquals(1, handed.size)
        assertNull("a friend gone gets nothing", juniper.post("nobody") { id, at -> Message.CampSignal(id, at, campId, CampSignalType.JOIN) })
    }

    @Test
    fun `a member's HERE is handed on and acknowledged but never kept, so 9 members' every 30 s write nothing (cm1)`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        val handed = ArrayList<Message>()
        wren.plug { _, message -> handed += message }
        val seen = wrenState.now.friends.single().seen
        repeat(3) { juniper.post(wrenOnJuniper.id) { id, at -> Message.CampSignal(id, at, campId, CampSignalType.HERE) } }
        wren.sync()
        assertEquals(3, handed.count { (it as Message.CampSignal).type == CampSignalType.HERE })
        assertTrue("acknowledged, so the server lets them go", server.waiting(juniperOnWren.inBox).isEmpty())
        // Not among the ids kept to drop a copy sent again (a HERE heard twice says the same), so it pushes none out.
        assertEquals(seen, wrenState.now.friends.single().seen)
        // Any other signal is kept as before.
        juniper.post(wrenOnJuniper.id) { id, at -> Message.CampSignal(id, at, campId, CampSignalType.ASK_SKIP, seq = 4) }
        wren.sync()
        assertEquals(seen.size + 1, wrenState.now.friends.single().seen.size)
    }

    @Test
    fun `a card, with a song's file or not, goes to the history and is handed on once`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        val handed = ArrayList<Pair<String, Message>>()
        wren.plug { friend, message -> handed += friend.id to message }
        val file = SongFile("audio-mp3:" + "a1".repeat(32), "mp3", "Zm9vYmFyYmF6cXV4MTIzNA", host, 8_400_000, 9, now + 3 * 86_400_000L, key = "k".repeat(43), token = "t".repeat(43))
        val card = Card(CardKind.SONG, listOf(lantern), file = file)
        juniper.send(wrenOnJuniper.id, card)
        // A moment later, so the history's newest first is the song's card (cards of one instant go by their random ids).
        advanceTimeBy(1)
        juniper.send(wrenOnJuniper.id, song)
        advanceTimeBy(Huddle.UNDO_MS + 1)
        wren.sync()
        assertEquals(listOf(song, card), wren.cards().map { it.card })
        // Every card is handed on (the notifications of lane A5 show plain ones too); the file's parts take only their own.
        assertEquals(listOf(juniperOnWren.id to card, juniperOnWren.id to song), handed.map { it.first to (it.second as Message.Share).card })
        wren.sync()
        assertEquals(2, handed.size)
    }

    @Test
    fun `two friends' messages in one read are handed on as the server got them, whichever friend is first`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (rook, _) = phone("Rook")
        val (_, wrenOnJuniper) = friends(wren, juniper)
        val wrenOnRook = (rook.accept(checkNotNull(rook.parse(link(wren)))) as Accepted.Joined).friend
        assertTrue(wren.sync())
        val handed = ArrayList<String>()
        wren.plug { friend, _ -> handed += friend.name }
        val join = { id: String, at: Long -> Message.CampSignal(id, at, campId, CampSignalType.JOIN) }
        rook.post(wrenOnRook.id, make = join)
        val first = server.waiting(wrenOnRook.outBox).single().data
        juniper.post(wrenOnJuniper.id, make = join)
        rook.post(wrenOnRook.id, make = join)
        // A copy of the first keeps the first's place.
        server.replay(wrenOnRook.outBox, first)
        assertTrue(wren.sync())
        assertEquals(listOf("Rook", "Juniper", "Rook"), handed)
    }

    @Test
    fun `a Camp's song file is in neither phone's You and name nor Sent to you, still handed on, and the same song sent with Send is`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        val handed = ArrayList<Message>()
        wren.plug { _, message -> handed += message }
        val file = SongFile("audio-mp3:" + "a1".repeat(32), "mp3", "Zm9vYmFyYmF6cXV4MTIzNA", host, 8_400_000, 9, now + 3 * 86_400_000L, key = "k".repeat(43), token = "t".repeat(43))
        val camp = Card(CardKind.SONG, listOf(lantern), file = file.copy(campId = campId))
        val sent = Card(CardKind.SONG, listOf(lantern), file = file)
        juniper.send(wrenOnJuniper.id, camp)
        advanceTimeBy(1)
        juniper.send(wrenOnJuniper.id, sent)
        advanceTimeBy(Huddle.UNDO_MS + 1)
        wren.sync()
        assertEquals(listOf(sent), wren.thread(juniperOnWren.id, 0, 10).map { it.card })
        assertEquals(listOf(sent), wren.cards().map { it.card })
        assertEquals(listOf(sent), wren.inbox.first().map { it.card })
        assertEquals("the host's own side too", listOf(sent), juniper.thread(wrenOnJuniper.id, 0, 10).map { it.card })
        assertEquals("the Camp still gets its song", listOf(camp, sent), handed.map { (it as Message.Share).card })
    }

    @Test
    fun `a friend's wake-up address and level come in their profile, a card wakes their phone with it, and one gone is forgotten until their next profile`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, juniperState) = phone("Juniper")
        val (_, wrenOnJuniper) = friends(wren, juniper)
        assertEquals("friends made on 4.2 know each other's level from the invite", Messages.LEVEL, wrenState.now.friends.single().level)
        assertEquals(Messages.LEVEL, wrenOnJuniper.level)
        assertTrue(wren.setPush(push()))
        assertEquals(push(), wrenState.now.push)
        juniper.sync()
        assertEquals(push(), juniperState.now.friends.single().push)
        val sends = server.requests.count { it == "send" }
        assertTrue("the same address again tells nobody", wren.setPush(push()))
        assertTrue("kept meanwhile, as Firebase told it by itself", wren.setPush(push(), over = HuddleState()))
        assertFalse("another kept since it was asked for", wren.setPush(push(2), over = HuddleState()))
        assertEquals(push(), wrenState.now.push)
        assertEquals(sends, server.requests.count { it == "send" })

        juniper.send(wrenOnJuniper.id, song)
        advanceTimeBy(Huddle.UNDO_MS + 1)
        assertEquals(listOf(push()), server.woken)
        juniper.played(bell, now + testScheduler.currentTime)
        juniper.listening(NowState.PLAYING, 0, now + testScheduler.currentTime) { bell to false }
        advanceTimeBy(Huddle.NOW_GAP_MS + 1)
        assertEquals("a play and a now wake nobody", listOf(push()), server.woken)
        juniper.post(wrenOnJuniper.id, wake = true) { id, at -> Message.CampSignal(id, at, campId, CampSignalType.INVITE, song = lantern, startedAt = at) }
        assertEquals("a Camp invite wakes their phone", listOf(push(), push()), server.woken)

        server.goneWakes = setOf(push())
        juniper.send(wrenOnJuniper.id, song)
        advanceTimeBy(Huddle.UNDO_MS + 1)
        assertNull("gone: forgotten", juniperState.now.friends.single().push)
        assertTrue(juniperState.now.outbox.isEmpty())
        assertTrue(wren.setPush(push(2)))
        juniper.sync()
        assertEquals("their next profile brings the new one", push(2), juniperState.now.friends.single().push)
    }

    @Test
    fun `an address asked for before a friend went is not kept, whether you removed them or they you`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (rook, _) = phone("Rook")
        val (_, juniperOnWren) = friends(juniper, wren)
        val (wrenOnRook, _) = friends(rook, wren)
        val first = wren.partings
        assertTrue(wren.remove(juniperOnWren.id))
        assertFalse("you removed one", wren.setPush(push(), gone = first))
        val second = wren.partings
        assertTrue(rook.remove(wrenOnRook.id))
        assertTrue(wren.sync())
        assertTrue(wrenState.now.friends.isEmpty())
        assertFalse("one removed you", wren.setPush(push(), gone = second))
        assertNull(wrenState.now.push)
        assertTrue("asked for since", wren.setPush(push(), gone = wren.partings))
    }

    @Test
    fun `friends from before 4_2 learn this KJB's level at its first sync, once`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, juniperState) = phone("Juniper")
        friends(wren, juniper)
        // As a 4.1 phone left them: neither told its level.
        wrenState.change { it.copy(level = 1, friends = it.friends.map { friend -> friend.copy(level = 1) }) }
        juniperState.change { it.copy(friends = it.friends.map { friend -> friend.copy(level = 1) }) }
        wren.sync()
        assertEquals(Messages.LEVEL, wrenState.now.level)
        juniper.sync()
        assertEquals(Messages.LEVEL, juniperState.now.friends.single().level)
        // Juniper's answer, and Wren's to it: Wren knew of no level of Juniper's either.
        wren.sync()
        juniper.sync()
        val sends = server.requests.count { it == "send" }
        wren.sync()
        juniper.sync()
        assertEquals("told once", sends, server.requests.count { it == "send" })
    }

    @Test
    fun `a friend whose older KJB let your level go learns it once they update, and the answers stop`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, juniperState) = phone("Juniper")
        val (juniperOnWren, _) = friends(wren, juniper)
        // As a 4.1 phone left them: neither told its level.
        listOf(wrenState, juniperState).forEach { phone -> phone.change { state -> state.copy(level = 1, friends = state.friends.map { it.copy(level = 1) }) } }
        // Wren updates first and tells Juniper, whose KJB 4.1 reads the profile without the level and acknowledges it.
        wren.sync()
        val told = server.waiting(juniperOnWren.outBox)
        assertEquals(1, told.size)
        assertTrue(server.ack(mapOf(juniperOnWren.outBox to told.single().seq)))
        // Juniper updates: their level goes to Wren, and Wren's answer tells them Wren's, as Wren knew of none newer.
        juniper.sync()
        wren.sync()
        assertEquals(Messages.LEVEL, wrenState.now.friends.single().level)
        juniper.sync()
        assertEquals(Messages.LEVEL, juniperState.now.friends.single().level)
        // Juniper answers that once too (Wren was at 1 on their phone); Wren knew Juniper's level by then, so nobody answers again.
        wren.sync()
        val sends = server.requests.count { it == "send" }
        juniper.sync()
        wren.sync()
        juniper.sync()
        assertEquals("no answer to an answer", sends, server.requests.count { it == "send" })
    }

    @Test
    fun `a friend's profile is answered with yours when it tells a newer level than you knew, never the same or an older one`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, juniperState) = phone("Juniper")
        friends(wren, juniper)
        // Juniper's phone lost Wren's level (their older KJB let it go).
        juniperState.change { it.copy(friends = it.friends.map { friend -> friend.copy(level = 1) }) }
        assertTrue(wren.setPush(push()))
        var sends = server.requests.count { it == "send" }
        juniper.sync()
        assertEquals(Messages.LEVEL, juniperState.now.friends.single().level)
        assertEquals("a newer level is answered", sends + 1, server.requests.count { it == "send" })
        assertEquals(Kind.PROFILE, server.kinds.values.last())

        assertTrue(wren.setPush(push(2)))
        sends = server.requests.count { it == "send" }
        juniper.sync()
        assertEquals("the same level is not", sends, server.requests.count { it == "send" })

        // A newer KJB of Wren's that went back to this one: the newest profile wins, and it is not answered.
        juniperState.change { it.copy(friends = it.friends.map { friend -> friend.copy(level = Messages.LEVEL + 1) }) }
        assertTrue(wren.setPush(push(3)))
        sends = server.requests.count { it == "send" }
        juniper.sync()
        assertEquals(Messages.LEVEL, juniperState.now.friends.single().level)
        assertEquals("an older level is not", sends, server.requests.count { it == "send" })
    }

    @Test
    fun `a song file's synced lyrics go beside its card to the friend's features, never into the history (4_3)`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (_, wrenOnJuniper) = friends(wren, juniper)
        val handed = ArrayList<Message>()
        wren.plug { _, message -> handed += message }
        val file = SongFile("audio-mp3:" + "a1".repeat(32), "mp3", "Zm9vYmFyYmF6cXV4MTIzNA", host, 8_400_000, 9, now + 3 * 86_400_000L, key = "k".repeat(43), token = "t".repeat(43))
        val card = Card(CardKind.SONG, listOf(lantern), file = file)
        val lyrics = CardLyrics("[00:10.000]Paper boats at dawn\n[00:20.500]Harbour lights below\n[00:31.250]Rowing home again\n", LyricsStatus.AI_TRANSCRIBED)
        juniper.send(wrenOnJuniper.id, card, lyrics = lyrics)
        advanceTimeBy(Huddle.UNDO_MS + 1)
        wren.sync()
        assertEquals(lyrics, (handed.single() as Message.Share).lyrics)
        assertEquals(listOf(card), wren.cards().map { it.card })
    }

    @Test
    fun `friends of a 4_2 phone learn at its first sync on a newer KJB what it speaks, once`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, juniperState) = phone("Juniper")
        friends(wren, juniper)
        // As a 4.2 phone left them.
        wrenState.change { it.copy(level = Messages.FILE_LEVEL, friends = it.friends.map { friend -> friend.copy(level = Messages.FILE_LEVEL) }) }
        juniperState.change { it.copy(friends = it.friends.map { friend -> friend.copy(level = Messages.FILE_LEVEL) }) }
        wren.sync()
        juniper.sync()
        assertEquals(Messages.LEVEL, juniperState.now.friends.single().level)
        // Juniper's answer, and Wren's to it: Wren had Juniper at 4.2 too.
        wren.sync()
        assertEquals(Messages.LEVEL, wrenState.now.friends.single().level)
        juniper.sync()
        val sends = server.requests.count { it == "send" }
        wren.sync()
        juniper.sync()
        assertEquals("told once", sends, server.requests.count { it == "send" })
    }

    @Test
    fun `the server's clock is read for a Camp`() = runTest {
        val (wren, _) = phone("Wren")
        testScheduler.advanceTimeBy(5_000)
        assertEquals(now + 5_000 + 0.456, wren.serverClock()!!.serverMs, 0.0)
        server.online = false
        assertNull(wren.serverClock())
    }

    @Test
    fun `KJB in front and a live Camp hold one read between them, until both let go`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        friends(wren, juniper)
        val before = server.fetches
        val front = wren.syncWhileInFront()
        val camp = wren.syncWhileInFront()
        runCurrent()
        assertEquals("one read held, not two", before + 1, server.fetches)
        front.cancel()
        juniper.listening(NowState.PLAYING, 0, now + testScheduler.currentTime) { bell to false }
        advanceTimeBy(Huddle.NOW_GAP_MS)
        runCurrent()
        assertEquals("the Camp still holds one", before + 2, server.fetches)
        camp.cancel()
        juniper.listening(NowState.PAUSED, 0, now + testScheduler.currentTime) { bell to false }
        advanceTimeBy(Huddle.NOW_GAP_MS)
        runCurrent()
        advanceTimeBy(Huddle.HOUR_MS)
        assertEquals("the read still held answers, and none after it", before + 2, server.fetches)
    }

    @Test
    fun `a join sent again that the server no longer knows within the week adds nobody, as its first accept never landed`() = runTest {
        // Council c2 (both reviewers): an accept the server kept answers the same join as joined for a week (API.md).
        val (wren, wrenState) = phone("Wren")
        val (juniper, juniperState) = phone("Juniper")
        val invite = juniper.parse(link(wren))!!
        server.online = false
        assertEquals(Accepted.NoAnswer, juniper.accept(invite))
        assertEquals("kept to send again", 1, juniperState.now.joins.size)
        server.online = true
        // Juniper said it did not work: Wren took the invite back.
        assertEquals(Cancelled.Done, wren.cancel(wrenState.now.invites.single().token))
        assertEquals(Accepted.Expired, juniper.accept(invite))
        assertTrue(juniperState.now.friends.isEmpty())
        assertTrue(juniperState.now.joins.isEmpty())
        assertTrue("Wren's next invite joins", juniper.accept(juniper.parse(link(wren))!!) is Accepted.Joined)
    }

    @Test
    fun `a join sent again past the week of an accept that landed still joins, as the server let the used invite go`() = runTest {
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val invite = juniper.parse(link(wren))!!
        server.lostAccepts = 1
        assertEquals(Accepted.NoAnswer, juniper.accept(invite))
        assertTrue(wren.sync())
        advanceTimeBy(Huddle.INVITE_KEPT_MS + 1)
        server.used.clear()
        val joined = juniper.accept(invite) as Accepted.Joined
        assertEquals(wrenState.now.friends.single().outBox, joined.friend.inBox)
    }

    @Test
    fun `two taps on one link at once send one join, so an answer lost to the first never ends the friendship`() = runTest {
        // Council c2 (Grok): DataStore's write suspends, so both taps read no join before either kept one.
        val (wren, wrenState) = phone("Wren")
        val memory = MemoryHuddle(HuddleState(name = "Juniper"))
        val slow = object : HuddleStorage {
            override val state = memory.state

            override suspend fun change(change: (HuddleState) -> HuddleState): Boolean {
                delay(10)
                return memory.change(change)
            }
        }
        val juniper = Huddle(slow, server, host, hosts, { now + testScheduler.currentTime }, random, backgroundScope, history(), photos = tempPhotos(), opens = { it.picture != null })
        val invite = checkNotNull(juniper.parse(link(wren)))
        server.acceptDelay = 1_000
        server.lostAccepts = 1
        val one = async { juniper.accept(invite) }
        val two = async { juniper.accept(invite) }
        val answers = listOf(one.await(), two.await())
        assertEquals("$answers", listOf(Accepted.NoAnswer), answers.filterNot { it is Accepted.Joined })
        assertTrue(wren.sync())
        assertEquals(wrenState.now.friends.single().outBox, memory.now.friends.single().inBox)
        assertTrue(memory.now.joins.isEmpty())
    }

    @Test
    fun `in front, invites are asked at most every 30 s however often friends' news answers the held read`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        friends(wren, juniper)
        link(wren)
        val asked = server.requests.count { it == "inviteStatus" }
        val front = wren.syncWhileInFront()
        repeat(20) {
            juniper.listening(if (it % 2 == 0) NowState.PAUSED else NowState.PLAYING, 0, now + testScheduler.currentTime) { bell to false }
            advanceTimeBy(3_000)
        }
        val checks = server.requests.count { it == "inviteStatus" } - asked
        assertTrue("$checks invite checks in a minute", checks in 1..3)
        front.cancel()
    }

    @Test
    fun `in front, invites the server does not answer never hold back friends' news`() = runTest {
        val logged = ArrayList<String>()
        val (wren, _) = phone("Wren", log = { logged += it })
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, _) = friends(wren, juniper)
        link(wren)
        server.silent = setOf("inviteStatus")
        val front = wren.syncWhileInFront()
        runCurrent()
        juniper.listening(NowState.PLAYING, 0, now + testScheduler.currentTime) { bell to false }
        advanceTimeBy(Huddle.NOW_GAP_MS + 1)
        juniper.listening(NowState.PAUSED, 1_000, now + testScheduler.currentTime) { bell to false }
        advanceTimeBy(Huddle.NOW_GAP_MS + 1)
        runCurrent()
        assertEquals(NowState.PAUSED, wren.state.first().live[juniperOnWren.id]?.state)
        assertTrue(logged.toString(), logged.none { it.startsWith("huddle: sync failed") })
        front.cancel()
    }

    @Test
    fun `an invite cancelled after a friend accepted it adds them as a sync would, never a friendship only their phone keeps`() = runTest {
        // Council c2 (Claude): the delete would make the accept used, and the joiner keeps a friend nobody reads.
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val joined = juniper.accept(juniper.parse(link(wren))!!) as Accepted.Joined
        // Council c2 round 2 (Claude): the friend came silently; the cancel says who had joined.
        val cancelled = wren.cancel(wrenState.now.invites.single().token)
        assertEquals(Cancelled.Joined(wrenState.now.friends.single()), cancelled)
        assertEquals(listOf("Juniper"), wrenState.now.friends.map { it.name })
        assertEquals(joined.friend.inBox, wrenState.now.friends.single().outBox)
        assertTrue(wrenState.now.invites.isEmpty())
    }

    @Test
    fun `a friend's mailboxes the server did not drop when they went are dropped at a later sync`() = runTest {
        // Council c2 (Grok): remove and a goodbye dropped them once, and a failure was forgotten.
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (rook, _) = phone("Rook")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        val (wrenOnRook, rookOnWren) = friends(rook, wren)
        juniper.send(wrenOnJuniper.id, song)
        rook.send(wrenOnRook.id, song)
        advanceTimeBy(Huddle.UNDO_MS + 1)
        server.silent = setOf("dropBoxes")
        assertTrue(wren.remove(juniperOnWren.id))
        assertTrue(rook.remove(wrenOnRook.id))
        wren.sync()
        assertTrue("not dropped yet", juniperOnWren.inBox in server.boxes && rookOnWren.inBox in server.boxes)
        server.silent = emptySet()
        assertTrue(wren.sync())
        assertFalse(juniperOnWren.inBox in server.boxes)
        assertFalse(rookOnWren.inBox in server.boxes)
        assertFalse(rookOnWren.outBox in server.boxes)
    }

    @Test
    fun `a mailbox drop the server refuses is not asked again, and one without an answer is asked once a sync`() = runTest {
        // Council c2 round 2 (Claude): a drop refused for good was asked again at every sync, at its start and its end.
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (rook, _) = phone("Rook")
        val (juniperOnWren, _) = friends(wren, juniper)
        friends(rook, wren)
        val drops = { server.requests.count { it == "dropBoxes" } }
        server.silent = setOf("dropBoxes")
        assertTrue(wren.remove(juniperOnWren.id))
        var before = drops()
        wren.sync()
        assertEquals("no answer: asked once a sync", before + 1, drops())
        server.silent = emptySet()
        server.refusing = setOf("dropBoxes")
        wren.sync()
        assertTrue("the server's no ends it", wrenState.now.dropping.isEmpty())
        before = drops()
        wren.sync()
        assertEquals(before, drops())
    }

    @Test
    fun `a friend's mailbox is dropped by the sync that reads their goodbye`() = runTest {
        // Council c2 round 2 review (Grok): asked only at a sync's start, it waited for the next sync, and a wake makes one sync.
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        assertTrue(wren.remove(juniperOnWren.id))
        assertTrue(juniper.sync())
        assertFalse(wrenOnJuniper.inBox in server.boxes)
    }

    @Test
    fun `a card goes to the parts plugged in once, also one the server sends again long after, and one whose read could not be written`() = runTest {
        // Council c2 (Claude): past the newest 200 messages seen, a card sent again notified again.
        val (wren, wrenState) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        val handed = ArrayList<String>()
        wren.plug { _, message -> if (message is Message.Share) handed += message.id }
        val first = checkNotNull(juniper.send(wrenOnJuniper.id, song))
        advanceTimeBy(Huddle.UNDO_MS + 1)
        val data = server.waiting(juniperOnWren.inBox).single().data
        wrenState.writable = false
        assertFalse(wren.sync())
        wrenState.writable = true
        assertTrue(wren.sync())
        assertEquals(listOf(first), handed)
        repeat(200) { juniper.send(wrenOnJuniper.id, Card(CardKind.SONG, listOf(bell), note = "song $it")) }
        advanceTimeBy(Huddle.UNDO_MS + 1)
        assertTrue(wren.sync())
        assertEquals(201, handed.size)
        server.replay(juniperOnWren.inBox, data)
        assertTrue(wren.sync())
        assertEquals("sent again long after: no part hears it twice", 1, handed.count { it == first })
    }

    @Test
    fun `a card the server sends again while the history cannot be read goes to no part twice`() = runTest {
        // Grok review (c2fix): a history read that failed counted the card as new, though it was kept already.
        val history = history()
        val (wren, _) = phone("Wren", history = history)
        val (juniper, _) = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        val handed = ArrayList<String>()
        wren.plug { _, message -> if (message is Message.Share) handed += message.id }
        juniper.send(wrenOnJuniper.id, song)
        advanceTimeBy(Huddle.UNDO_MS + 1)
        val data = server.waiting(juniperOnWren.inBox).single().data
        assertTrue(wren.sync())
        assertEquals(1, handed.size)
        server.replay(juniperOnWren.inBox, data)
        history.readsFail = true
        wren.sync()
        assertEquals(1, handed.size)
    }

    @Test
    fun `one friend's slow network holds back no other friend's newer now, and never lands an older now after a newer one`() = runTest {
        // Council c2 round 2 (Claude): the sends to every friend waited together, so a pause waited on one friend's slow send.
        val (wren, _) = phone("Wren")
        val (rook, _) = phone("Rook")
        val (juniper, _) = phone("Juniper")
        val (_, wrenOnJuniper) = friends(wren, juniper)
        val (_, rookOnJuniper) = friends(rook, juniper)
        server.sendDelays = mapOf(rookOnJuniper.outBox to 10_000L)
        juniper.listening(NowState.PLAYING, 0, now + testScheduler.currentTime) { lantern to false }
        advanceTimeBy(Huddle.NOW_GAP_MS)
        runCurrent()
        juniper.listening(NowState.PAUSED, 1_000, now + testScheduler.currentTime) { lantern to false }
        advanceTimeBy(Huddle.NOW_GAP_MS)
        runCurrent()
        wren.sync()
        assertEquals("not held back by Rook's slow send", listOf(NowState.PAUSED), wren.state.first().live.values.map { it.state })
        assertTrue(server.waiting(wrenOnJuniper.outBox).isNotEmpty())
        advanceTimeBy(30_000)
        runCurrent()
        rook.sync()
        assertEquals("the pause landed after the play it replaces", listOf(NowState.PAUSED), rook.state.first().live.values.map { it.state })
    }

    @Test
    fun `a read whose answer comes back late never puts an older now back over the newer one a later read kept`() = runTest {
        // Council c2 round 3 (Grok): the linger keep, a held read and a wake sync could each be reading at once, and the one
        // that kept last wrote the friend's now, older or not: they showed playing after they paused.
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        friends(wren, juniper)
        juniper.listening(NowState.PLAYING, 0, now + testScheduler.currentTime) { lantern to false }
        advanceTimeBy(Huddle.NOW_GAP_MS)
        runCurrent()
        server.answerDelay = 60_000
        val late = async { wren.sync() }
        runCurrent()
        server.answerDelay = 0
        juniper.listening(NowState.PAUSED, 1_000, now + testScheduler.currentTime) { lantern to false }
        advanceTimeBy(Huddle.NOW_GAP_MS)
        runCurrent()
        val later = async { wren.sync() }
        late.await()
        later.await()
        assertEquals(listOf(NowState.PAUSED), wren.state.first().live.values.map { it.state })
    }

    @Test
    fun `the job of telling friends is over once each got it, once a newer one replaces it, and after its last try`() = runTest {
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        friends(wren, juniper)
        val paused = juniper.listening(NowState.PAUSED, 9_000, now) { lantern to false }
        advanceTimeBy(Huddle.NOW_GAP_MS - 1)
        assertTrue(paused.isActive)
        advanceTimeBy(2)
        assertTrue("told", paused.isCompleted)

        server.online = false
        val replaced = juniper.listening(NowState.PAUSED, 9_000, now) { lantern to false }
        advanceTimeBy(Huddle.NOW_GAP_MS + 1)
        assertTrue(replaced.isActive)
        val last = juniper.listening(NowState.PAUSED, 10_000, now) { lantern to false }
        advanceTimeBy(2_000)
        assertTrue("replaced", replaced.isCompleted)
        advanceTimeBy(100_000)
        assertTrue(last.isActive)
        advanceTimeBy(20_000)
        assertTrue("given up", last.isCompleted)
    }

    @Test
    fun `friends are told of the library's music only, nothing is read while none gets your plays, and what it lacks only when given`() = runTest {
        val music = song("Music/Paper Lantern.mp3")
        val book = song("Audiobooks/Quiet Orchard.m4b")
        val marked = song("Music/Night Readings/01 Lantern Keeper.mp3")
        // Marked and hidden: in no book of the library, and no song of it.
        val hidden = song("Music/Night Readings/02 Quiet Orchard.mp3")
        // Marked Not a book, then hidden while a Camp plays it: only its path looks like a book's.
        val kept = song("Audiobooks/Brass Bell.m4b")
        val podcast = song("Podcasts/Tide Talk.mp3", isPodcast = true)
        var reads = 0
        val library = flow {
            reads++
            emit(LibraryState.Loading)
            delay(1_000)
            emit(LibraryState.Ready(Library.of(listOf(music, book, marked, hidden, kept, podcast), Settings(library = LibrarySettings(hiddenSongs = listOf(hidden.ref, kept.ref))), BookMarks(songs = setOf(marked.path, hidden.path), notSongs = setOf(kept.path)))))
        }
        val favourites = flowOf(listOf(music.ref))
        val (wren, _) = phone("Wren")
        val (juniper, _) = phone("Juniper")
        assertNull(juniper.sharedSong(music.path, library, favourites))
        val (_, wrenOnJuniper) = friends(wren, juniper)
        juniper.sharePlays(wrenOnJuniper.id, false)
        assertNull(juniper.sharedSong(music.path, library, favourites))
        assertEquals(0, reads)

        juniper.sharePlays(wrenOnJuniper.id, true)
        assertEquals(Messages.song(music) to true, juniper.sharedSong(music.path, library, favourites))
        assertEquals(Messages.song(music) to false, juniper.sharedSong(music.path, library, flowOf(emptyList())))
        for (none in listOf(book, marked, hidden, podcast)) assertNull(none.path, juniper.sharedSong(none.path, library, favourites, inCamp = { bell }))
        assertEquals(bell to false, juniper.sharedSong(kept.path, library, favourites, inCamp = { bell }))

        val gone = song("Music/Brass Bell.mp3")
        assertNull(juniper.sharedSong(gone.path, library, favourites))
        assertEquals(bell to false, juniper.sharedSong(gone.path, library, favourites, inCamp = { bell }))
        assertEquals(Messages.song(gone) to false, juniper.sharedSong(gone.path, library, favourites, arriving = { gone }, inCamp = { bell }))
    }
}
