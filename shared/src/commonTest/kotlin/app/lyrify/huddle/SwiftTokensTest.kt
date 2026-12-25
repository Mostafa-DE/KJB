package app.lyrify.huddle

import app.lyrify.SecureRandom
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The iPhone's wake-up address over a stand-in for Swift's Firebase, which answers each step when the test says. */
@OptIn(ExperimentalCoroutinesApi::class)
class SwiftTokensTest {
    private val asked = ArrayList<String>()

    /** Whether the build has Firebase's config, null for no answer. */
    private var config: Boolean? = true

    /** Apple's answer to a registration, null for none. */
    private var apple: Boolean? = true

    /** What Firebase answers, null for nothing at all. */
    private var token: (() -> String?)? = { "wren-1" }

    /** A delete's error, null for no answer: Firebase's 6 until an address was first asked for (FIRMessagingTokenOperation.m, 13.2.0). */
    private var deleted: (() -> Int?)? = { if (checkedIn) null else 6 }
    private var checkedIn = false

    /** Firebase holds Apple's token: without it, it makes no address. */
    private var holdsApples = false
    private var registered: ((Boolean) -> Unit)? = null
    private var starting: ((Boolean) -> Unit)? = null

    private val firebase = object : SwiftFirebase {
        override fun start(answer: (Boolean) -> Unit) {
            asked += "start"
            starting = answer
            config?.let(answer)
        }

        override fun register(answer: (Boolean) -> Unit) {
            asked += "register"
            val told = { given: Boolean ->
                if (given) holdsApples = true
                answer(given)
            }
            registered = told
            apple?.let(told)
        }

        override fun token(answer: (String?) -> Unit) {
            asked += "token"
            checkedIn = checkedIn || holdsApples
            token?.let { answer(if (holdsApples) it() else null) }
        }

        override fun deleteToken(answer: (Int?) -> Unit) {
            asked += "delete"
            deleted?.let { answer(it()) }
        }
    }
    private val tokens = SwiftTokens(firebase)

    @Test
    fun `Firebase is asked for an address only once Apple's own token is there`() = runTest {
        // Firebase refuses an address asked for before it has Apple's token.
        apple = null
        val address = async { tokens.token() }
        runCurrent()
        assertEquals(listOf("start", "register"), asked)
        checkNotNull(registered)(true)
        assertEquals("wren-1", address.await())
        assertEquals(listOf("start", "register", "token"), asked)
    }

    @Test
    fun `an iPhone Apple gives no token has no address and Firebase is not asked`() = runTest {
        apple = false
        assertEquals(null, tokens.token())
        assertEquals(listOf("start", "register"), asked)
    }

    @Test
    fun `with no answer from Apple the try ends and a later one asks again`() = runTest {
        apple = null
        assertNotNull(withTimeoutOrNull(60_000) { listOf(tokens.token()) }, "the try goes on for good")
        assertEquals(listOf("start", "register"), asked)
        val late = checkNotNull(registered)
        val again = async { tokens.token() }
        runCurrent()
        // Apple's answer to the first try, come while the second one waits for its own.
        late(false)
        runCurrent()
        checkNotNull(registered)(true)
        assertEquals("wren-1", again.await())
        assertEquals(listOf("start", "register", "start", "register", "token"), asked)
    }

    @Test
    fun `with no answer from Firebase an address is none and a delete is not done`() = runTest {
        token = null
        deleted = null
        assertNotNull(withTimeoutOrNull(5 * 60_000) { listOf(tokens.token()) }, "the address is waited on for good")
        assertTrue(currentTime >= 60_000, "Firebase's own requests take up to a minute, given up after $currentTime ms")
        assertEquals(false, assertNotNull(withTimeoutOrNull(5 * 60_000) { tokens.deleteToken() }, "the delete is waited on for good"))
        assertEquals(listOf("start", "register", "token", "start", "delete"), asked)
    }

    @Test
    fun `with no answer to Firebase's start the try ends and one that comes later still counts`() = runTest {
        config = null
        assertEquals(listOf(null), withTimeoutOrNull(5 * 60_000) { listOf(tokens.token()) }, "the start is waited on for good")
        assertEquals(90_000, currentTime)
        assertEquals(listOf("start"), asked)
        assertEquals(false, tokens.started)
        checkNotNull(starting)(true)
        assertEquals(true, tokens.started, "the address of a last friend gone now would be left live")
    }

    @Test
    fun `a build without Firebase's config asks Apple and Firebase for nothing`() = runTest {
        config = false
        assertEquals(null, tokens.token())
        assertEquals(false, tokens.deleteToken())
        assertEquals(listOf("start", "start"), asked)
        assertEquals(false, tokens.started)
    }

    @Test
    fun `an address is deleted once Firebase runs without asking Apple`() = runTest {
        // Made in a run of KJB before.
        checkedIn = true
        assertEquals(true, tokens.deleteToken())
        assertEquals(listOf("start", "delete"), asked)
        assertEquals(true, tokens.started)
        // FIRMessagingError's others, the network's (4) among them, and an unknown one (0).
        for (error in listOf(0, 1, 2, 3, 4, 5, 7)) {
            deleted = { error }
            assertEquals(false, tokens.deleteToken(), "error $error")
        }
        deleted = { 6 }
        assertEquals(true, tokens.deleteToken(), "none to delete")
    }

    @Test
    fun `an address Firebase tells by itself is a new one only from a delete to the next address asked for`() = runTest {
        fun counts() = tokens.telling()(HuddleState())
        checkedIn = true
        assertEquals(false, counts(), "one of a run before may still be there")
        deleted = { 4 }
        tokens.deleteToken()
        assertEquals(false, counts(), "not deleted")
        deleted = { 6 }
        tokens.deleteToken()
        assertEquals(true, counts(), "none was there")
        // Firebase's own answer comes too late: only its telling brings that address.
        token = null
        assertEquals(null, tokens.token())
        assertEquals(true, counts())
        token = { "wren-1" }
        assertEquals("wren-1", tokens.token())
        assertEquals(false, counts(), "friends may know it now")
    }

    @Test
    fun `an address told before a delete counts no more once that is done however late it is looked at`() = runTest {
        checkedIn = true
        val told = tokens.telling()
        assertEquals(true, told(HuddleState(push = "wren-0")), "in place of the one kept")
        assertEquals(true, tokens.deleteToken())
        assertEquals(false, told(HuddleState()), "the one deleted")
        assertEquals("wren-1", tokens.token())
        assertEquals(false, told(HuddleState(push = "wren-1")), "the one deleted, over the new one")
        assertEquals(true, tokens.telling()(HuddleState(push = "wren-1")), "Firebase's next")
    }

    @Test
    fun `a new iPhone's first friends are told its address and once one goes the others are told a new one also while KJB starts`() = runTest {
        token = { "wren-${asked.count { it == "delete" }}" }
        fun friend(name: String) = Friend("f-$name", name, "out-$name", "in-$name", HuddleCrypto.encode(ByteArray(32)), HuddleCrypto.encode(ByteArray(32)), "join-$name", addedAt = 1)
        val held = MutableStateFlow(HuddleState(name = "Wren", self = "s-wren", level = Messages.LEVEL))
        val storage = object : HuddleStorage {
            override val state = held

            override suspend fun change(change: (HuddleState) -> HuddleState): Boolean {
                held.value = change(held.value)
                return true
            }
        }
        val photos = object : HuddlePhotos {
            override val shown: StateFlow<Map<String, NowCover>> = MutableStateFlow(emptyMap())
            override suspend fun load(): Map<String, NowCover> = shown.value
            override suspend fun put(id: String, photo: NowCover?): Boolean = false
            override suspend fun keep(ids: Set<String>) = Unit
        }
        val sent = ArrayList<String>()
        val server = HuddleClient("kjb.test", "KJB", { request ->
            sent += checkNotNull(request.body).decodeToString()
            HttpAnswer.Answered(if (request.url.endsWith("messages/send")) 201 else 200, emptyMap(), "{}".encodeToByteArray())
        }, clock = { currentTime }, ticks = { currentTime * 1_000_000 })
        val huddle = Huddle(storage, server, "kjb.test", listOf("kjb.test"), { currentTime }, SecureRandom(), backgroundScope, HuddleBackupTest.MemoryHuddleLog(), photos = photos, opens = { false })
        val address = PushAddress(huddle, tokens, backgroundScope)
        val run = backgroundScope.launch { address.keep() }
        runCurrent()
        assertEquals(emptyList(), asked, "no friend, no Firebase")

        held.value = held.value.copy(friends = listOf(friend("Kit"), friend("Rook")))
        runCurrent()
        assertEquals("wren-1", held.value.push)
        assertEquals(emptyList(), held.value.outbox)
        for (box in listOf("out-Kit", "out-Rook")) assertEquals(1, sent.count { box in it }, box)

        // No network for Firebase at first.
        deleted = { 4 }
        assertTrue(huddle.remove("f-Kit"))
        runCurrent()
        assertEquals(null, held.value.push)
        sent.clear()
        deleted = { null }
        advanceTimeBy(PushAddress.RETRY_MS + 1)
        assertEquals("wren-3", held.value.push)
        assertEquals(1, sent.count { "out-Rook" in it })
        assertEquals(0, sent.count { "out-Kit" in it })

        // KJB starts again, and the first sync reads that Kit went while Apple's answer is waited for.
        run.cancel()
        held.value = held.value.copy(friends = held.value.friends + friend("Kit"))
        val before = held.value
        apple = null
        backgroundScope.launch { address.keep() }
        runCurrent()
        assertTrue(huddle.remove("f-Kit"))
        sent.clear()
        apple = true
        checkNotNull(registered)(true)
        runCurrent()
        assertEquals("wren-4", held.value.push, "Kit knows the address before")
        // Firebase told it by itself while Kit was still there.
        address.newToken("wren-3", over = before)
        runCurrent()
        assertEquals(1, sent.count { "out-Rook" in it })
    }
}
