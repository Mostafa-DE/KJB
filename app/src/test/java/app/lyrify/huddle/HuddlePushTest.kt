package app.lyrify.huddle

import android.app.NotificationManager
import app.lyrify.ui.picture
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom
import kotlin.time.Duration.Companion.seconds

/**
 * KJB 4.2's wake-ups and notifications (spec 4, lane A5) between made-up phones on one fake server: what shows only while
 * KJB is not in front, on which channel, the wake-up address told to friends and changed when a friend goes, and a
 * wake-up that carries nothing but makes KJB read its sealed messages.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HuddlePushTest {
    private val server = FakeServer()
    private val host = "kjb-huddle.up.railway.app"
    private val now = 1_700_000_000_000L
    private val random = SecureRandom()
    private val histories = ArrayList<JdbcHuddleLog>()
    private val campId = "Y2FtcC1vbmUtMTIzNDU2Nw"

    @After
    fun close() = histories.forEach(JdbcHuddleLog::close)

    /**
     * Firebase as a phone sees it: one address until it is deleted, then a new one. [slow]: an address takes a moment to
     * come back once made, as Google's does; [stuck]: a minute, cancelled or not; [failDeletes]: that many deletes fail first (no network); [offline]: no
     * address comes back; [asked]: how many times one was asked for; [onNew]: Firebase's onNewToken, called a second
     * after a new address is made, as Firebase calls it once a deleted one is made again.
     */
    private class FakeTokens : PushTokens {
        var made = 0
        var deletes = 0
        var asked = 0
        var current: String? = null
        var slow = false
        var stuck = false
        var failDeletes = 0
        var offline = false
        var onNew: (String) -> Unit = {}
        override var started = false

        override suspend fun token(): String? {
            started = true
            asked++
            if (offline) return null
            val token = current ?: address(++made).also { current = it }.also(onNew)
            if (slow) delay(10)
            if (stuck) withContext(NonCancellable) { delay(60_000) }
            return token
        }

        override suspend fun deleteToken(): Boolean {
            started = true
            if (failDeletes > 0) {
                failDeletes--
                return false
            }
            deletes++
            current = null
            return true
        }
    }

    /** The notifications a phone shows, the Camps whose invite went, and what became of the one of friends asking to join its own. */
    private class Shown : PushNotices {
        val notices = ArrayList<PushNotice>()
        val over = ArrayList<String>()
        val knocks = ArrayList<String>()
        var beforeKnocked: () -> Unit = {}

        override fun show(notice: PushNotice) {
            notices += notice
        }

        override fun campOver(campId: String) {
            over += campId
        }

        override fun knocked() {
            beforeKnocked()
            knocks += "knocked"
        }

        override fun knockOver() {
            knocks += "over"
        }
    }

    private class Phone(val huddle: Huddle, val state: MemoryHuddle, val push: HuddlePush, val tokens: FakeTokens, val shown: Shown)

    /** A phone named [name] whose song files keep [asks] (SongFiles.asks): none unless a test says. */
    private fun TestScope.phone(name: String, openCamps: Boolean = false, asks: () -> List<ResendAsk> = { emptyList() }): Phone {
        server.clock = { now + testScheduler.currentTime }
        val state = MemoryHuddle(HuddleState(name = name))
        val huddle = Huddle(state, server, host, listOf(host), { now + testScheduler.currentTime }, random, backgroundScope, JdbcHuddleLog().also(histories::add), photos = tempPhotos(), opens = { it.picture != null })
        val tokens = FakeTokens()
        val shown = Shown()
        val push = HuddlePush(huddle, tokens, shown, backgroundScope, asks = asks, openCamps = { openCamps })
        huddle.plug(push)
        return Phone(huddle, state, push, tokens, shown)
    }

    /** [a] invites [b], [b] accepts, [a] sees the join: the friend each is to the other. */
    private suspend fun friends(a: Phone, b: Phone): Pair<Friend, Friend> {
        val link = (a.huddle.invite(null) as Invited.Link).text
        val accepted = b.huddle.accept(checkNotNull(b.huddle.parse(link))) as Accepted.Joined
        assertTrue(a.huddle.sync())
        return a.state.now.friends.single { it.joinId == accepted.friend.joinId } to accepted.friend
    }

    private val song = Card(CardKind.SONG, listOf(lantern), note = "for the drive")

    @Test
    fun `a friend's card shows a notification only while KJB is not in front, and a play or a now never does`() = runTest {
        val wren = phone("Wren")
        val juniper = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        val front = wren.push.inFront()
        runCurrent()
        juniper.huddle.send(wrenOnJuniper.id, song)
        advanceTimeBy(Huddle.UNDO_MS + 1)
        wren.huddle.sync()
        assertTrue("in front, the card shows in KJB only", wren.shown.notices.isEmpty())

        front.cancel()
        runCurrent()
        juniper.huddle.played(bell, now + testScheduler.currentTime)
        juniper.huddle.listening(NowState.PLAYING, 0, now + testScheduler.currentTime) { bell to false }
        val album = Card(CardKind.ALBUM, listOf(lantern, bell), name = "Harbour Glass")
        val id = juniper.huddle.send(wrenOnJuniper.id, album)
        advanceTimeBy(Huddle.UNDO_MS + Huddle.NOW_GAP_MS + 1)
        wren.huddle.sync()
        assertEquals(listOf(PushNotice.CardSent(juniperOnWren.id, "Juniper", checkNotNull(id), album)), wren.shown.notices)
        wren.huddle.sync()
        assertEquals("each card once", 1, wren.shown.notices.size)
    }

    @Test
    fun `KJB is in front from the moment it comes there, so a card the first sync reads shows no notification`() = runTest {
        val wren = phone("Wren")
        val juniper = phone("Juniper")
        val (_, wrenOnJuniper) = friends(wren, juniper)
        juniper.huddle.send(wrenOnJuniper.id, song)
        advanceTimeBy(Huddle.UNDO_MS + 1)
        // As HuddleHost does: the hold and the sync start together, the sync may read before the hold's coroutine runs.
        val front = wren.push.inFront()
        wren.huddle.sync()
        assertTrue(wren.shown.notices.isEmpty())
        front.cancel()
    }

    @Test
    fun `a Camp's song file is the Camp's, never a song sent to you`() = runTest {
        val wren = phone("Wren")
        val juniper = phone("Juniper")
        val (_, wrenOnJuniper) = friends(wren, juniper)
        val file = SongFile("audio-mp3:" + "a1".repeat(32), "mp3", "Zm9vYmFyYmF6cXV4MTIzNA", host, 8_400_000, 9, now + 3 * 86_400_000L, key = "k".repeat(43), token = "t".repeat(43), campId = campId)
        juniper.huddle.send(wrenOnJuniper.id, Card(CardKind.SONG, listOf(lantern), file = file))
        advanceTimeBy(Huddle.UNDO_MS + 1)
        wren.huddle.sync()
        assertTrue(wren.shown.notices.isEmpty())
    }

    @Test
    fun `a Camp invite asks to join on the Camp channel, and the Camp's end takes it away, in front or not`() = runTest {
        val wren = phone("Wren")
        val juniper = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        juniper.huddle.post(wrenOnJuniper.id, wake = true) { id, at -> Message.CampSignal(id, at, campId, CampSignalType.INVITE, song = lantern, startedAt = at) }
        wren.huddle.sync()
        val invite = PushNotice.CampStarted(juniperOnWren.id, "Juniper", campId, lantern)
        assertEquals(listOf(invite), wren.shown.notices)
        assertEquals(HuddlePush.CAMP, invite.channel)

        wren.push.inFront()
        runCurrent()
        juniper.huddle.post(wrenOnJuniper.id) { id, at -> Message.CampSignal(id, at, campId, CampSignalType.END) }
        wren.huddle.sync()
        assertEquals(listOf(campId), wren.shown.over)
        assertEquals(1, wren.shown.notices.size)
    }

    @Test
    fun `an open Camp's invite shows a notification only to one who turned it on, an invite to you always (cm1)`() = runTest {
        val wren = phone("Wren")
        val rook = phone("Rook", openCamps = true)
        val juniper = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        val (juniperOnRook, rookOnJuniper) = friends(rook, juniper)
        for (to in listOf(wrenOnJuniper, rookOnJuniper)) {
            juniper.huddle.post(to.id, wake = true) { id, at -> Message.CampSignal(id, at, campId, CampSignalType.INVITE, song = lantern, startedAt = at, join = CampJoin.FREE) }
        }
        wren.huddle.sync()
        rook.huddle.sync()
        // Wren left it off (the default): the open Camp shows in KJB only.
        assertTrue(wren.shown.notices.isEmpty())
        assertEquals(listOf(PushNotice.CampStarted(juniperOnRook.id, "Juniper", campId, lantern)), rook.shown.notices)
        // Invited by name, as before 4.3: a notification whatever the setting.
        juniper.huddle.post(wrenOnJuniper.id, wake = true) { id, at -> Message.CampSignal(id, at, campId, CampSignalType.INVITE, song = lantern, startedAt = at) }
        wren.huddle.sync()
        assertEquals(listOf(PushNotice.CampStarted(juniperOnWren.id, "Juniper", campId, lantern)), wren.shown.notices)
    }

    @Test
    fun `a Camp invite from a host on a KJB before 4_4 shows no notification, as this phone cannot join it (ss1)`() = runTest {
        val wren = phone("Wren")
        val juniper = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        wren.state.change { it.copy(friends = it.friends.map { friend -> friend.copy(level = Messages.LYRICS_LEVEL) }) }
        juniper.huddle.post(wrenOnJuniper.id, wake = true) { id, at -> Message.CampSignal(id, at, campId, CampSignalType.INVITE, song = lantern, startedAt = at) }
        wren.huddle.sync()
        // Its card reads "Needs KJB 4.4" in KJB instead.
        assertTrue(wren.shown.notices.isEmpty())
        wren.state.change { it.copy(friends = it.friends.map { friend -> friend.copy(level = Messages.CAMP_LEVEL) }) }
        juniper.huddle.post(wrenOnJuniper.id, wake = true) { id, at -> Message.CampSignal(id, at, campId, CampSignalType.INVITE, song = lantern, startedAt = at) }
        wren.huddle.sync()
        assertEquals(listOf(PushNotice.CampStarted(juniperOnWren.id, "Juniper", campId, lantern)), wren.shown.notices)
    }

    @Test
    fun `a friend asking to join the Camp shows while KJB is not in front, each once, till none asks or KJB is opened`() = runTest {
        val wren = phone("Wren")
        val hosting = CampView(CampPhase.HOSTING, campId)
        val camp = MutableStateFlow(hosting)
        fun asks(vararg names: String) {
            camp.value = hosting.copy(knocks = names.map { CampKnock("f-$it", it) })
            runCurrent()
        }
        fun told(why: String, vararg what: String) {
            assertEquals(why, what.toList(), wren.shown.knocks)
            wren.shown.knocks.clear()
        }
        backgroundScope.launch { wren.push.knocks(camp) }
        runCurrent()
        told("one that a KJB Android ended left behind goes", "over")
        asks("Kit")
        told("Kit asks", "knocked")
        camp.value = camp.value.copy(waiting = true)
        runCurrent()
        told("another change of the Camp")
        asks("Kit", "Rook")
        told("Rook asks too", "knocked")
        asks("Kit")
        told("Rook answered, Kit still asks")
        asks()
        told("none asks", "over")
        asks("Kit")
        told("Kit asks again", "knocked")

        val front = wren.push.inFront()
        told("KJB opened, before anything else runs", "over")
        asks("Kit", "Rook")
        told("in front the Camp asks by itself")
        front.cancel()
        runCurrent()
        told("KJB left with both asks seen")
        asks("Kit", "Rook", "Auk")
        told("Auk asks", "knocked")
    }

    @Test
    fun `KJB leaves the front at once, also while its check of the address waits on, so an ask and a card show`() = runTest {
        val wren = phone("Wren")
        val juniper = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        val camp = MutableStateFlow(CampView(CampPhase.HOSTING, campId))
        backgroundScope.launch { wren.push.knocks(camp) }
        wren.tokens.stuck = true
        val front = wren.push.inFront()
        runCurrent()
        assertEquals("the check waits", 1, wren.tokens.asked)
        wren.shown.knocks.clear()
        front.cancel()
        camp.value = camp.value.copy(knocks = listOf(CampKnock("f-kit", "Kit")))
        runCurrent()
        assertEquals(listOf("knocked"), wren.shown.knocks)
        val id = juniper.huddle.send(wrenOnJuniper.id, song)
        advanceTimeBy(Huddle.UNDO_MS + 1)
        wren.huddle.sync()
        assertEquals(listOf(PushNotice.CardSent(juniperOnWren.id, "Juniper", checkNotNull(id), song)), wren.shown.notices)
    }

    @Test
    fun `the check of the address ends as KJB leaves the front, so an address that comes after is not told by it`() = runTest {
        val wren = phone("Wren")
        friends(wren, phone("Juniper"))
        wren.tokens.slow = true
        val front = wren.push.inFront()
        runCurrent()
        assertEquals("the check waits", 1, wren.tokens.asked)
        front.cancel()
        advanceTimeBy(1_000)
        assertNull(wren.state.now.push)
    }

    @Test
    fun `an ask to join that shows just as KJB comes to the front goes`() = runTest {
        val wren = phone("Wren")
        val camp = MutableStateFlow(CampView(CampPhase.HOSTING, campId, knocks = listOf(CampKnock("f-kit", "Kit"))))
        // KJB opens on the main thread once the ask was weighed, with nothing shown yet to take away.
        wren.shown.beforeKnocked = { wren.push.inFront() }
        backgroundScope.launch { wren.push.knocks(camp) }
        runCurrent()
        assertEquals(listOf("over", "knocked", "over"), wren.shown.knocks)
    }

    @Test
    fun `Huddle's three channels, Camp invites alert, songs from friends as usual, transfers quietly`() {
        assertEquals(
            listOf("huddle_camp" to NotificationManager.IMPORTANCE_HIGH, "huddle_songs" to NotificationManager.IMPORTANCE_DEFAULT, "huddle_transfers" to NotificationManager.IMPORTANCE_LOW),
            HuddlePush.CHANNELS.map { it.id to it.importance },
        )
        assertEquals(listOf(HuddlePush.CAMP, HuddlePush.SONGS, HuddlePush.TRANSFERS), HuddlePush.CHANNELS)
        assertEquals(3, HuddlePush.CHANNELS.map { it.title }.distinct().size)
        assertEquals(HuddlePush.SONGS, PushNotice.CardSent("f", "Juniper", "c", song).channel)
    }

    @Test
    fun `the wake-up address is made once Huddle has a friend, told to friends, and changed when a friend goes`() = runTest {
        val wren = phone("Wren")
        val juniper = phone("Juniper")
        val robbet = phone("Robbet")
        backgroundScope.launch { wren.push.address.keep() }
        runCurrent()
        assertFalse("no friend, no Firebase", wren.tokens.started)
        assertNull(wren.state.now.push)

        val (juniperOnWren, _) = friends(wren, juniper)
        friends(wren, robbet)
        runCurrent()
        assertEquals(address(1), wren.state.now.push)
        juniper.huddle.sync()
        robbet.huddle.sync()
        assertEquals(address(1), juniper.state.now.friends.single().push)
        assertEquals(address(1), robbet.state.now.friends.single().push)

        // Juniper is removed: they know the old address, so it goes and a new one is told to the friends left.
        assertTrue(wren.huddle.remove(juniperOnWren.id))
        runCurrent()
        assertEquals("once at the start, once for the friend gone", 2, wren.tokens.deletes)
        assertEquals(address(2), wren.state.now.push)
        robbet.huddle.sync()
        assertEquals(address(2), robbet.state.now.friends.single().push)

        // A friend made later learns it at the join, either way round.
        val siskin = phone("Siskin")
        friends(siskin, wren)
        // The joiner's profile goes in the background, as its join's answer.
        runCurrent()
        siskin.huddle.sync()
        assertEquals(address(2), siskin.state.now.friends.single().push)
        val avocet = phone("Avocet")
        friends(wren, avocet)
        avocet.huddle.sync()
        assertEquals(address(2), avocet.state.now.friends.single().push)

        // KJB back in front asks again: Firebase's own change while KJB was away is told too.
        wren.tokens.current = address(3)
        wren.push.inFront()
        runCurrent()
        assertEquals(address(3), wren.state.now.push)
    }

    @Test
    fun `the address is made once when KJB starts and comes to the front together, never one already deleted`() = runTest {
        val wren = phone("Wren")
        val juniper = phone("Juniper")
        friends(wren, juniper)
        wren.tokens.slow = true
        // As a start of KJB with friends and no address (a restored backup): the graph's keeper and HuddleHost's hold at once.
        backgroundScope.launch { wren.push.address.keep() }
        wren.push.inFront()
        advanceTimeBy(1_000)
        assertEquals("one address made", 1, wren.tokens.made)
        assertEquals(1, wren.tokens.deletes)
        assertEquals(address(1), wren.state.now.push)
    }

    @Test
    fun `a delete that fails when a friend goes is tried again, so the friend gone never keeps a live address`() = runTest {
        val wren = phone("Wren")
        val juniper = phone("Juniper")
        val robbet = phone("Robbet")
        backgroundScope.launch { wren.push.address.keep() }
        val (juniperOnWren, _) = friends(wren, juniper)
        friends(wren, robbet)
        runCurrent()
        // KJB stays in front: its next hold would try again, but none comes.
        wren.push.inFront()
        runCurrent()
        assertEquals(address(1), wren.state.now.push)

        wren.tokens.failDeletes = 1
        assertTrue(wren.huddle.remove(juniperOnWren.id))
        runCurrent()
        assertNull(wren.state.now.push)
        advanceTimeBy(PushAddress.RETRY_MS + 1)
        assertEquals(address(2), wren.state.now.push)
        robbet.huddle.sync()
        assertEquals(address(2), robbet.state.now.friends.single().push)
    }

    @Test
    fun `a friend who goes while the keeper waits to tell the address has it changed at once, not after the wait`() = runTest {
        // c2 claude-r5: the keeper's wait (up to an hour) held its collect, so the friend gone kept a live address till then.
        val wren = phone("Wren")
        val juniper = phone("Juniper")
        val robbet = phone("Robbet")
        backgroundScope.launch { wren.push.address.keep() }
        val (juniperOnWren, _) = friends(wren, juniper)
        friends(wren, robbet)
        runCurrent()
        assertEquals(address(1), wren.state.now.push)
        // The server is down: Firebase's new address cannot be told, so the keeper tries again, waiting longer each time.
        server.online = false
        wren.tokens.current = address(7)
        wren.push.inFront()
        advanceTimeBy(3 * 60 * 60_000L)
        assertEquals(address(7), wren.state.now.push)
        assertEquals(1, wren.tokens.deletes)

        assertTrue(wren.huddle.remove(juniperOnWren.id))
        runCurrent()
        assertEquals("the address Juniper knows is deleted at once", 2, wren.tokens.deletes)
        assertNotEquals(address(7), wren.state.now.push)
    }

    @Test
    fun `an address that changes while the keeper's try is telling the old one is tried at once, not after the wait (P-129)`() = runTest {
        // Council r2 (Opus): the wait's key was read after the try, so a change during it was already in the key.
        val wren = phone("Wren")
        val juniper = phone("Juniper")
        backgroundScope.launch { wren.push.address.keep() }
        val (juniperOnWren, _) = friends(wren, juniper)
        runCurrent()
        assertEquals(address(1), wren.state.now.push)
        // The server is down and Juniper's box slow: each flush takes 10 s, setPush's first, then the keeper's.
        server.online = false
        server.sendDelays = mapOf(juniperOnWren.outBox to 10_000L)
        wren.tokens.current = address(7)
        wren.push.address.newToken(address(7))
        advanceTimeBy(15_000)
        val asked = wren.tokens.asked
        // setPush writes the address outside Huddle's lock, while the keeper's flush still runs.
        wren.tokens.current = address(9)
        launch { wren.huddle.setPush(address(9)) }
        advanceTimeBy(15_000)
        assertTrue("asked again once its try ended", wren.tokens.asked > asked)
    }

    @Test
    fun `an address Firebase could not give is asked again, so friends learn it without KJB being opened`() = runTest {
        // Council c2 (both reviewers): no address and no network stopped the keeper until the friends or the address changed.
        val wren = phone("Wren")
        val juniper = phone("Juniper")
        backgroundScope.launch { wren.push.address.keep() }
        wren.tokens.offline = true
        friends(wren, juniper)
        runCurrent()
        assertNull(wren.state.now.push)
        wren.tokens.offline = false
        advanceTimeBy(PushAddress.RETRY_MS + 1)
        assertEquals(address(1), wren.state.now.push)
        juniper.huddle.sync()
        assertEquals(address(1), juniper.state.now.friends.single().push)
    }

    @Test
    fun `an address huddle json could not keep is asked again, so friends learn it without KJB being opened`() = runTest {
        // Grok review (c2fix): a setPush that could not be written counted as done, and the keeper stopped.
        val wren = phone("Wren")
        val juniper = phone("Juniper")
        friends(wren, juniper)
        wren.state.writable = false
        backgroundScope.launch { wren.push.address.keep() }
        runCurrent()
        assertNull(wren.state.now.push)
        wren.state.writable = true
        advanceTimeBy(PushAddress.RETRY_MS + 1)
        assertEquals("a new one, the old one deleted as none was kept", address(2), wren.state.now.push)
        juniper.huddle.sync()
        assertEquals(address(2), juniper.state.now.friends.single().push)
    }

    @Test
    fun `a new address from Firebase is kept and told on Huddle's own scope, never on Firebase's thread`() = runTest {
        // Council c2 (both reviewers): onNewToken waited on the server, holding the thread that also delivers wake-ups.
        val wren = phone("Wren")
        val juniper = phone("Juniper")
        friends(wren, juniper)
        wren.push.address.newToken(address(7))
        runCurrent()
        assertEquals(address(7), wren.state.now.push)
        juniper.huddle.sync()
        assertEquals(address(7), juniper.state.now.friends.single().push)
        val service = java.io.File("src/main/java/app/lyrify/huddle/HuddlePush.kt").readText().substringAfter("override fun onNewToken(token: String) {").substringBefore("\n    }\n")
        assertFalse(service, service.contains("runBlocking"))
        assertTrue(service, service.contains("HuddleGraph.push(applicationContext).address.newToken(token)"))
    }

    @Test
    fun `a new address from Firebase that huddle json could not keep is kept and told once it can be`() = runTest {
        // Council c2 round 2 (Grok): onNewToken's address was written once, and a write that failed was never tried again.
        val wren = phone("Wren")
        val juniper = phone("Juniper")
        friends(wren, juniper)
        backgroundScope.launch { wren.push.address.keep() }
        runCurrent()
        wren.tokens.current = address(7)
        wren.state.writable = false
        wren.push.address.newToken(address(7))
        runCurrent()
        wren.state.writable = true
        advanceTimeBy(PushAddress.RETRY_MS + 1)
        assertEquals(address(7), wren.state.now.push)
        juniper.huddle.sync()
        assertEquals(address(7), juniper.state.now.friends.single().push)
    }

    @Test
    fun `a new address from Firebase the server did not take is told once it answers, without KJB coming to the front`() = runTest {
        // Council c2 round 4 (Grok): kept was counted as told, and a later setPush of the same address told nobody, so
        // friends kept the dead address and no wake-up came to tell them the new one.
        val wren = phone("Wren")
        val juniper = phone("Juniper")
        friends(wren, juniper)
        backgroundScope.launch { wren.push.address.keep() }
        runCurrent()
        assertEquals(address(1), wren.state.now.push)
        server.online = false
        wren.tokens.current = address(7)
        wren.push.address.newToken(address(7))
        runCurrent()
        assertEquals(address(7), wren.state.now.push)
        server.online = true
        advanceTimeBy(PushAddress.RETRY_MS + 1)
        juniper.huddle.sync()
        assertEquals(address(7), juniper.state.now.friends.single().push)
        val sends = server.requests.count { it == "send" }
        advanceTimeBy(2 * 60 * 60_000)
        assertEquals("told once, then no more tries", sends, server.requests.count { it == "send" })
    }

    @Test
    fun `a new address a friend's full mailbox refused is told again by the keeper once the mailbox takes it`() = runTest {
        // c2 claude-r5: a refused profile counted as told, so the keeper stopped and the address went only at the next sync.
        val wren = phone("Wren")
        val juniper = phone("Juniper")
        friends(wren, juniper)
        backgroundScope.launch { wren.push.address.keep() }
        runCurrent()
        assertEquals(address(1), wren.state.now.push)
        server.refusing = setOf("send")
        wren.tokens.current = address(7)
        wren.push.address.newToken(address(7))
        runCurrent()
        assertEquals(address(7), wren.state.now.push)
        server.refusing = emptySet()
        advanceTimeBy(PushAddress.RETRY_MS + 1)
        juniper.huddle.sync()
        assertEquals(address(7), juniper.state.now.friends.single().push)
    }

    @Test
    fun `a new address huddle json cannot keep while none is kept never starts a loop that deletes address after address`() = runTest {
        // Council c2 round 3 (Claude): with no address kept, each retry of a new one deleted it, so Firebase made another,
        // which started one more retry, never cancelled.
        val wren = phone("Wren")
        val juniper = phone("Juniper")
        friends(wren, juniper)
        assertNull(wren.state.now.push)
        wren.tokens.onNew = { token -> backgroundScope.launch { delay(1_000); wren.push.address.newToken(token) } }
        wren.state.writable = false
        backgroundScope.launch { wren.push.address.keep() }
        advanceTimeBy(150_000)
        assertEquals("the keeper's own tries only: at once, then a minute later", 2, wren.tokens.deletes)
        wren.state.writable = true
        advanceTimeBy(60_000)
        assertEquals("the keeper's third try, two minutes after its second", address(3), wren.state.now.push)
        juniper.huddle.sync()
        assertEquals(address(3), juniper.state.now.friends.single().push)
        advanceTimeBy(2 * 60 * 60_000)
        assertEquals("nothing deleted once one is kept", 3, wren.tokens.deletes)
    }

    @Test
    fun `new addresses huddle json cannot keep are tried again by one retry, a minute later, with the address Firebase has then`() = runTest {
        // Council c2 round 3 (Claude): each new address started its own retry, at once, and none was ever cancelled.
        val wren = phone("Wren")
        val juniper = phone("Juniper")
        friends(wren, juniper)
        backgroundScope.launch { wren.push.address.keep() }
        runCurrent()
        assertEquals(address(1), wren.state.now.push)
        val asked = wren.tokens.asked
        wren.state.writable = false
        listOf(address(7), address(8), address(9)).forEach { token ->
            wren.tokens.current = token
            wren.push.address.newToken(token)
        }
        runCurrent()
        assertEquals("none asked again at once", asked, wren.tokens.asked)
        advanceTimeBy(PushAddress.RETRY_MS + 1)
        assertEquals("one retry for all three", asked + 1, wren.tokens.asked)
        wren.state.writable = true
        advanceTimeBy(2 * PushAddress.RETRY_MS + 1)
        assertEquals(address(9), wren.state.now.push)
        juniper.huddle.sync()
        assertEquals(address(9), juniper.state.now.friends.single().push)
    }

    @Test
    fun `a retry of a new address waiting when a friend goes leaves the address to the keeper, never deleting one more`() = runTest {
        // Grok review (c2fix round 3): the retry waited out its minute, then deleted the address beside the keeper.
        val wren = phone("Wren")
        val juniper = phone("Juniper")
        val robbet = phone("Robbet")
        val (juniperOnWren, _) = friends(wren, juniper)
        friends(wren, robbet)
        backgroundScope.launch { wren.push.address.keep() }
        runCurrent()
        assertEquals(address(1), wren.state.now.push)
        wren.state.writable = false
        wren.push.address.newToken(address(7))
        runCurrent()
        wren.state.writable = true
        assertTrue(wren.huddle.remove(juniperOnWren.id))
        wren.state.writable = false
        val deletes = wren.tokens.deletes
        advanceTimeBy(150_000)
        assertEquals("the keeper's own tries only: at once, then a minute later", deletes + 2, wren.tokens.deletes)
    }

    @Test
    fun `an older address from Firebase written after the newer one gives way to the one Firebase has`() = runTest {
        // Council c2 round 2 review (Grok): newToken writes outside addressing, so an older callback can land last.
        val wren = phone("Wren")
        val juniper = phone("Juniper")
        friends(wren, juniper)
        backgroundScope.launch { wren.push.address.keep() }
        runCurrent()
        val newer = checkNotNull(wren.tokens.current)
        assertEquals(newer, wren.state.now.push)
        wren.push.address.newToken(address(7))
        runCurrent()
        assertEquals(newer, wren.state.now.push)
        juniper.huddle.sync()
        assertEquals(newer, juniper.state.now.friends.single().push)
    }

    @Test
    fun `a friend asking for a song's file again shows on the songs channel while KJB is not in front`() = runTest {
        val wren = phone("Wren")
        val juniper = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        val hash = "audio-mp3:" + "a1".repeat(32)
        juniper.huddle.post(wrenOnJuniper.id, wake = true) { id, at -> Message.CampSignal(id, at, null, CampSignalType.RESEND, song = lantern, hash = hash, fileId = "Zm9vYmFyYmF6cXV4MTIzNA") }
        wren.huddle.sync()
        val asked = PushNotice.SongAsked(juniperOnWren.id, "Juniper", lantern)
        assertEquals(listOf<PushNotice>(asked), wren.shown.notices)
        assertEquals(HuddlePush.SONGS, asked.channel)

        wren.push.inFront()
        juniper.huddle.post(wrenOnJuniper.id, wake = true) { id, at -> Message.CampSignal(id, at, null, CampSignalType.RESEND, song = bell, hash = hash, fileId = "Zm9vYmFyYmF6cXV4MTIzNA") }
        wren.huddle.sync()
        assertEquals("in front, the Huddle page shows it", 1, wren.shown.notices.size)
    }

    @Test
    fun `a friend's Get your copy kept for you to choose shows on the songs channel, one sent at once or not here shows nothing`() = runTest(timeout = 30.seconds) {
        // 4.2 integration (gc1's Ask me before sending, a5's notices): SongFiles has kept the ask, or not, before this part hears it.
        val kept = ArrayList<ResendAsk>()
        val wren = phone("Wren") { kept }
        val juniper = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        juniper.huddle.post(wrenOnJuniper.id, wake = true) { id, at -> Message.CampSignal(id, at, null, CampSignalType.WANT, song = bell) }
        wren.huddle.sync()
        assertTrue("sent at once, or not here: nothing to choose", wren.shown.notices.isEmpty())

        kept += ResendAsk(juniperOnWren.id, lantern, hash = null, fileId = null, at = now)
        juniper.huddle.post(wrenOnJuniper.id, wake = true) { id, at -> Message.CampSignal(id, at, null, CampSignalType.WANT, song = lantern) }
        wren.huddle.sync()
        val asked = PushNotice.SongAsked(juniperOnWren.id, "Juniper", lantern, copy = true)
        assertEquals(listOf<PushNotice>(asked), wren.shown.notices)
        assertEquals(HuddlePush.SONGS, asked.channel)
        // An ask to send a song file again is not one for your copy, even of the same song.
        kept += ResendAsk(juniperOnWren.id, bell, hash = "audio-mp3:" + "a1".repeat(32), fileId = "Zm9vYmFyYmF6cXV4MTIzNA", at = now)
        juniper.huddle.post(wrenOnJuniper.id, wake = true) { id, at -> Message.CampSignal(id, at, null, CampSignalType.WANT, song = bell) }
        wren.huddle.sync()
        assertEquals(1, wren.shown.notices.size)
        // A need it to a card on request (u6) answers that card, never the ask kept for that song (council).
        juniper.huddle.post(wrenOnJuniper.id, wake = true) { id, at -> Message.CampSignal(id, at, null, CampSignalType.WANT, song = lantern, fileId = "Zm9vYmFyYmF6cXV4MTIzNA") }
        wren.huddle.sync()
        assertEquals(1, wren.shown.notices.size)

        wren.push.inFront()
        juniper.huddle.post(wrenOnJuniper.id, wake = true) { id, at -> Message.CampSignal(id, at, null, CampSignalType.WANT, song = lantern) }
        wren.huddle.sync()
        assertEquals("in front, the Huddle page shows it", 1, wren.shown.notices.size)
    }

    @Test
    fun `a friend's ask for your copy has Send and Not now on its notification, which answer it as the Huddle page does`() {
        // fx13: with Ask me, you choose from the notification too; a tap still opens what you and they sent each other.
        val push = java.io.File("src/main/java/app/lyrify/huddle/HuddlePush.kt").readText()
        val asked = push.substringAfter("is PushNotice.SongAsked -> ").substringBefore("\n    }\n")
        assertTrue(asked, asked.contains("R.string.huddle_file_send_again"))
        assertTrue(asked, asked.contains("R.string.huddle_file_not_now"))
        assertTrue(asked, asked.contains("SongAskReceiver::class.java"))
        val receiver = push.substringAfter("class SongAskReceiver : BroadcastReceiver() {").substringBefore("\n}\n")
        assertTrue(receiver, receiver.contains("goAsync()"))
        assertTrue(receiver, receiver.contains("HuddleGraph.files(context).reply("))
        assertTrue(java.io.File("src/main/AndroidManifest.xml").readText().contains("android:name=\".huddle.SongAskReceiver\""))
        // Its words: the friend wants your copy.
        assertTrue(java.io.File("src/main/res/values/strings_huddle.xml").readText().contains("""<string name="huddle_file_wants">%1${'$'}s wants your copy of %2${'$'}s</string>"""))
    }

    @Test
    fun `the graph plugs the song files before the notices, so a friend's ask is kept or sent by the time its notice is weighed`() {
        val graph = java.io.File("src/main/java/app/lyrify/huddle/HuddleGraph.kt").readText()
        assertTrue(graph.indexOf("made.plug(songs)") in 0 until graph.indexOf("made.plug(notifications)"))
        assertTrue(graph.contains("asks = songs.asks::value"))
    }

    @Test
    fun `a wake-up carries nothing, it only makes KJB read its sealed messages, which the notification is built from`() = runTest {
        assertTrue(HuddlePush.isWake(mapOf("w" to "1")))
        assertFalse(HuddlePush.isWake(emptyMap()))
        assertFalse("anything more is not KJB's", HuddlePush.isWake(mapOf("w" to "1", "title" to "Paper Lantern")))
        assertFalse(HuddlePush.isWake(mapOf("w" to "2")))

        val wren = phone("Wren")
        val juniper = phone("Juniper")
        backgroundScope.launch { wren.push.address.keep() }
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        runCurrent()
        juniper.huddle.sync()
        val id = juniper.huddle.send(wrenOnJuniper.id, song)
        advanceTimeBy(Huddle.UNDO_MS + 1)
        assertEquals("the card woke Wren's phone", listOf(address(1)), server.woken)
        assertTrue(wren.shown.notices.isEmpty())
        // The phone's wake-up: one sync, then the card is shown as it was sealed.
        assertTrue(wren.huddle.sync())
        assertEquals(listOf(PushNotice.CardSent(juniperOnWren.id, "Juniper", checkNotNull(id), song)), wren.shown.notices)
    }

    @Test
    fun `an iPhone's own notification says and is kept as the server's own is`() {
        val server = java.io.File("../huddle-server/src/lib/push.ts").readText()
        val strings = java.io.File("../shared-ui/src/commonMain/composeResources/values/strings_huddle.xml").readText()
        val words = strings.substringAfter("<string name=\"huddle_notice_sent\">").substringBefore("</string>")
        assertTrue(words, server.contains("alert: { title: \"KJB\", body: \"$words\" }"))
        val notices = java.io.File("../shared-ui/src/iosMain/kotlin/app/lyrify/ui/UiGraph.ios.kt").readText().substringAfter("class IosNotices(").substringBefore("\n}\n")
        // No word of the server's to match, but iOS shows no notification without words.
        assertTrue("a knock's words", strings.substringAfter("<string name=\"camp_notice_knock\">", "").substringBefore("</string>").isNotBlank())
        assertTrue(server, server.contains("sound: \"default\""))
        for (line in listOf("override fun sent() = add(SENT, sent)", "override fun knocked() = add(KNOCK, knock)", "override fun knockOver() = remove(KNOCK)", "override fun opened() = remove(SENT, KNOCK)", "const val KNOCK = \"kjb-knock\"", "setTitle(\"KJB\")", "setBody(words)", "setSound(UNNotificationSound.defaultSound)")) assertTrue(line, notices.contains(line))
        assertTrue(notices, notices.contains("const val SENT = \"${server.substringAfter("\"apns-collapse-id\": \"").substringBefore('"')}\""))
        val given = "IosNotices(sent = getString(Res.string.huddle_notice_sent), knock = getString(Res.string.camp_notice_knock))"
        assertTrue(given, java.io.File("../shared-ui/src/iosMain/kotlin/app/lyrify/ui/MainViewController.kt").readText().contains(given))
    }

    companion object {
        /** A made-up wake-up address, as Firebase's look; [n] makes another. */
        fun address(n: Int): String = "cXk$n:APA91b" + "Qx_7-z".repeat(25)
    }
}
