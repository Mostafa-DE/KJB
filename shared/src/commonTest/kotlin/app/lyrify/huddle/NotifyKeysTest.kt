package app.lyrify.huddle

import app.lyrify.SecureRandom
import app.lyrify.settings.HuddleSettings
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** What the iPhone's notification extension is given, through Huddle's own events. */
@OptIn(ExperimentalCoroutinesApi::class)
class NotifyKeysTest {
    private val held = MutableStateFlow(HuddleState(name = "Wren", self = "s-wren", level = Messages.LEVEL))
    private val settings = MutableStateFlow(HuddleSettings())
    private val puts = ArrayList<String?>()
    private val logged = ArrayList<String>()
    private var closed = false

    /** The friends the newest item names: each one's shown name and level. */
    private val named: Map<String, String>?
        get() = puts.lastOrNull()?.let { item -> Json.parseToJsonElement(item).jsonObject.getValue("friends").jsonArray.map { it.jsonObject }.associate { it.getValue("name").toString().trim('"') to it.getValue("level").toString() } }

    private fun friend(name: String) = Friend("f-$name", name, "out-$name", "in-$name", HuddleCrypto.encode(ByteArray(32) { 3 }), HuddleCrypto.encode(KEY), "join-$name", addedAt = 1, level = 6, self = "s-$name", push = "push-$name")

    private fun TestScope.huddle(): Huddle {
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
            override suspend fun put(id: String, photo: NowCover?): Boolean = true
            override suspend fun keep(ids: Set<String>) = Unit
        }
        val server = HuddleClient("kjb.test", "KJB", { request ->
            val body = if (request.url.endsWith("messages/inbox")) waiting else "{}"
            HttpAnswer.Answered(if (request.url.endsWith("messages/send")) 201 else 200, emptyMap(), body.encodeToByteArray())
        }, clock = { currentTime }, ticks = { currentTime * 1_000_000 })
        return Huddle(storage, server, "kjb.test", listOf("kjb.test"), { currentTime }, SecureRandom(), backgroundScope, HuddleBackupTest.MemoryHuddleLog(), photos = photos, opens = { false })
    }

    /** What the server's inbox answers. */
    private var waiting = """{"now":0,"mailboxes":[]}"""

    private var seq = 0

    private fun posted(from: String, vararg messages: Message) {
        val sealed = messages.joinToString(",") { message ->
            """{"id":"${++seq}","sentAt":0,"data":"${HuddleCrypto.encode(HuddleCrypto.seal(KEY, Messages.encode(message), "in-$from".encodeToByteArray(), SecureRandom()))}"}"""
        }
        waiting = """{"now":0,"mailboxes":[{"mailbox":"in-$from","messages":[$sealed]}]}"""
    }

    private fun TestScope.kept(huddle: Huddle) {
        backgroundScope.launch {
            keepNotifyKeys(huddle.state, settings, { item -> !closed.also { if (!it) puts += item } }) { logged += it }
        }
        runCurrent()
    }

    @Test
    fun `the item holds each friend's mailbox and read key and shown name and level and nothing else of them`() = runTest {
        held.value = held.value.copy(friends = listOf(friend("Kit").copy(rename = "Kitten"), friend("Rook")))
        kept(huddle())
        val key = HuddleCrypto.encode(KEY)
        assertEquals(
            listOf<String?>("""{"openCamps":false,"asks":true,"friends":[{"box":"in-Kit","key":"$key","name":"Kitten","level":6},{"box":"in-Rook","key":"$key","name":"Rook","level":6}]}"""),
            puts.toList(),
        )
    }

    @Test
    fun `a join and a rename and a profile and a goodbye each change it and the last friend's goodbye takes it away`() = runTest {
        val huddle = huddle()
        kept(huddle)
        assertEquals(listOf<String?>(null), puts.toList(), "one a KJB before left goes")

        held.value = held.value.copy(friends = listOf(friend("Kit"), friend("Rook")))
        runCurrent()
        assertEquals(mapOf("Kit" to "6", "Rook" to "6"), named, "joined")

        assertTrue(huddle.rename("f-Kit", "Kitten"))
        runCurrent()
        assertEquals(mapOf("Kitten" to "6", "Rook" to "6"), named, "renamed")
        assertTrue(huddle.rename("f-Kit", null))
        runCurrent()
        assertEquals(mapOf("Kit" to "6", "Rook" to "6"), named, "their own name again")

        posted("Rook", Message.Profile("m1", 0, "Auk", self = "s-Rook", level = 7))
        assertTrue(huddle.sync())
        runCurrent()
        assertEquals(mapOf("Kit" to "6", "Auk" to "7"), named, "their new name and level")

        posted("Rook", Message.Bye("m2", 0))
        assertTrue(huddle.sync())
        runCurrent()
        assertEquals(mapOf("Kit" to "6"), named, "their goodbye")

        assertTrue(huddle.remove("f-Kit"))
        runCurrent()
        assertEquals(null, puts.last(), "removed, and nobody is left")
    }

    @Test
    fun `a friend's new key is in the item at once`() = runTest {
        held.value = held.value.copy(friends = listOf(friend("Kit")))
        kept(huddle())
        val fresh = HuddleCrypto.encode(ByteArray(32) { 9 })
        held.value = held.value.copy(friends = listOf(friend("Kit").copy(inKey = fresh)))
        runCurrent()
        assertEquals(2, puts.size)
        assertTrue(fresh in puts.last().orEmpty(), "${puts.last()}")
    }

    @Test
    fun `a restore brings its friends into the item and a Huddle started over takes it away`() = runTest {
        val section = assertNotNull(HuddleBackup.seal(HuddleState(name = "Wren", self = "s-wren", friends = listOf(friend("Kit"))), HuddleBackupTest.MemoryHuddleLog(), SecureRandom()))
        val huddle = huddle()
        kept(huddle)
        assertEquals(1, huddle.restore(section, CharArray(0)))
        runCurrent()
        assertEquals(mapOf("Kit" to "6"), named)

        held.value = HuddleState()
        runCurrent()
        assertEquals(null, puts.last())
    }

    @Test
    fun `a huddle_json that can't be read yet takes nothing away`() = runTest {
        held.value = HuddleState(standIn = true)
        kept(huddle())
        assertEquals(emptyList(), puts.toList())
        held.value = HuddleState(friends = listOf(friend("Kit")))
        runCurrent()
        assertEquals(mapOf("Kit" to "6"), named)
    }

    @Test
    fun `the settings a notification goes by are in the item and what it doesn't hold writes nothing`() = runTest {
        held.value = held.value.copy(friends = listOf(friend("Kit")))
        kept(huddle())
        settings.value = HuddleSettings(openCamps = true, askFirst = false)
        runCurrent()
        assertTrue(puts.lastOrNull().orEmpty().startsWith("""{"openCamps":true,"asks":false,"""), "$puts")
        settings.value = settings.value.copy(wifiOnly = true)
        held.value = held.value.copy(friends = held.value.friends.map { it.copy(lastPlayed = 5, seen = listOf("m1")) }, push = "wren-1")
        runCurrent()
        assertEquals(2, puts.size)
    }

    @Test
    fun `an item that can't be written is tried again and holds nothing up and names nobody in the log`() = runTest {
        closed = true
        held.value = held.value.copy(friends = listOf(friend("Kit")))
        val huddle = huddle()
        kept(huddle)
        assertTrue(huddle.rename("f-Kit", "Kitten"))
        runCurrent()
        assertEquals(emptyList(), puts.toList())
        assertTrue(logged.isNotEmpty())
        assertFalse(logged.any { "Kit" in it || "in-" in it || HuddleCrypto.encode(KEY) in it }, "$logged")
        closed = false
        advanceTimeBy(NOTIFY_AGAIN_MS + 1)
        assertEquals(mapOf("Kitten" to "6"), named)
        assertEquals(1, puts.size, "the newest only")
    }

    private companion object {
        val KEY = ByteArray(32) { 7 }
    }
}
