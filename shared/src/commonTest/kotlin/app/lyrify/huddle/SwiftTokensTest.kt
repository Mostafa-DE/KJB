package app.lyrify.huddle

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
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
    private var config = true

    /** Apple's answer to a registration, null for none. */
    private var apple: Boolean? = true

    /** What Firebase answers, null for nothing at all. */
    private var token: (() -> String?)? = { "wren-1" }
    private var deleted: Boolean? = true
    private var registered: ((Boolean) -> Unit)? = null

    private val firebase = object : SwiftFirebase {
        override var started = false

        override fun start(answer: (Boolean) -> Unit) {
            asked += "start"
            started = config
            answer(config)
        }

        override fun register(answer: (Boolean) -> Unit) {
            asked += "register"
            registered = answer
            apple?.let(answer)
        }

        override fun token(answer: (String?) -> Unit) {
            asked += "token"
            token?.let { answer(it()) }
        }

        override fun deleteToken(answer: (Boolean) -> Unit) {
            asked += "delete"
            deleted?.let(answer)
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
        apple = true
        assertEquals("wren-1", tokens.token())
        // Apple's answer to the first try, come too late, and a second one.
        late(true)
        late(false)
        assertEquals("wren-1", tokens.token())
    }

    @Test
    fun `with no answer from Firebase an address is none and a delete is not done`() = runTest {
        token = null
        deleted = null
        assertNotNull(withTimeoutOrNull(5 * 60_000) { listOf(tokens.token()) }, "the address is waited on for good")
        assertTrue(currentTime >= 60_000, "Firebase's own requests take up to a minute, given up after $currentTime ms")
        assertEquals(false, assertNotNull(withTimeoutOrNull(5 * 60_000) { tokens.deleteToken() }, "the delete is waited on for good"))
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
        assertEquals(true, tokens.deleteToken())
        assertEquals(listOf("start", "delete"), asked)
        assertEquals(true, tokens.started)
        deleted = false
        assertEquals(false, tokens.deleteToken())
    }
}
