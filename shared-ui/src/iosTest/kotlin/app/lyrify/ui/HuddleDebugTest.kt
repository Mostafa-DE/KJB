package app.lyrify.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.AnnotatedString
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.Friend
import app.lyrify.huddle.FriendPlay
import app.lyrify.huddle.HttpAnswer
import app.lyrify.huddle.HttpPort
import app.lyrify.huddle.HttpRequest
import app.lyrify.huddle.HuddleJson
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.IosHuddleGraph
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** Huddle's debug screen (I2c-c, design I2c-D6) over a graph in a folder of its own, with no network. On CI only, on the simulator. */
@OptIn(ExperimentalTestApi::class)
class HuddleDebugTest {
    private val folder = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-debug-${Random.nextLong().toULong()}"
    private val graphs = mutableListOf<IosHuddleGraph>()

    /** No network: nothing goes anywhere. */
    private val offline = object : HttpPort {
        override suspend fun exchange(request: HttpRequest): HttpAnswer = HttpAnswer.Unsent
    }

    /** A server that makes every invite asked and answers nothing else. */
    private val invites = object : HttpPort {
        override suspend fun exchange(request: HttpRequest): HttpAnswer =
            if (request.url.endsWith("invites/create")) HttpAnswer.Answered(201, emptyMap(), "{}".encodeToByteArray()) else HttpAnswer.Unsent
    }

    private fun graph(http: HttpPort = offline) = IosHuddleGraph(folder, "kjb-huddle.test", "kjb.test", "4.6.0", http).also { graphs += it }

    /** huddle.json as an earlier run of KJB left it, before the graph reads it. */
    private fun kept(state: HuddleState) {
        FileSystem.SYSTEM.createDirectories(folder / "huddle")
        FileSystem.SYSTEM.write(folder / "huddle" / "huddle.json") { writeUtf8(HuddleJson.encode(state)) }
    }

    private fun friend(id: String, name: String) = Friend(id, name, "out-$id", "in-$id", "outKey-$id", "inKey-$id", "join-$id", 1_000)

    private fun ComposeUiTest.waitForText(text: String) = waitUntil(timeoutMillis = TIMEOUT_MS) { onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    private fun field(text: String) = SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(text))

    @AfterTest
    fun close() = runBlocking {
        graphs.forEach { it.close() }
        FileSystem.SYSTEM.deleteRecursively(folder)
    }

    @Test
    fun `the screen shows no friends and an empty name on a new graph`() = runComposeUiTest {
        val made = graph()
        setContent { HuddleDebug(made.huddle) }
        waitForText("No friends yet")
        onNodeWithTag("huddle-name").assert(field(""))
    }

    @Test
    fun `the name kept shows in its field and Save keeps the one typed`() {
        val made = graph()
        runBlocking { made.huddle.setName("Wren") }
        runComposeUiTest {
            setContent { HuddleDebug(made.huddle) }
            waitUntil(timeoutMillis = TIMEOUT_MS) { onAllNodes(hasTestTag("huddle-name") and field("Wren")).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag("huddle-name").performTextReplacement("Kit")
            onNodeWithTag("huddle-save").performClick()
            waitForText("name: saved")
        }
        assertEquals("Kit", runBlocking { made.huddle.state.first().name })
    }

    @Test
    fun `friends show by name with their latest play`() = runComposeUiTest {
        kept(HuddleState(name = "Wren", friends = listOf(friend("f1", "Rook"), friend("f2", "Auk")), plays = listOf(FriendPlay("f1", 2_000, CardSong("Thunderstruck", "AC/DC", null, 292_000)))))
        val made = graph()
        setContent { HuddleDebug(made.huddle) }
        waitForText("Rook: Thunderstruck")
        waitForText("Auk: no play yet")
    }

    @Test
    fun `Make invite shows a code that opens as the invite`() {
        val made = graph(invites)
        runBlocking { made.huddle.setName("Wren") }
        runComposeUiTest {
            setContent { HuddleDebug(made.huddle) }
            waitForText("No friends yet")
            onNodeWithTag("huddle-invite").performClick()
            waitUntil(timeoutMillis = TIMEOUT_MS) { onAllNodesWithTag("huddle-invite-code").fetchSemanticsNodes().isNotEmpty() }
            val code = onNodeWithTag("huddle-invite-code").fetchSemanticsNode().config[SemanticsProperties.Text].joinToString("")
            assertEquals("Wren", assertNotNull(made.huddle.parse(code), code).name)
        }
    }

    @Test
    fun `with no answer Make invite and Sync now say so and a text that is no code joins nothing`() {
        kept(HuddleState(name = "Kit", friends = listOf(friend("f1", "Rook"))))
        val made = graph()
        runComposeUiTest {
            setContent { HuddleDebug(made.huddle) }
            waitForText("Rook: no play yet")
            onNodeWithTag("huddle-invite").performClick()
            waitForText("invite: NoAnswer")
            onNodeWithTag("huddle-code").performTextReplacement("not a code")
            onNodeWithTag("huddle-join").performClick()
            waitForText("join: NotACode")
            onNodeWithTag("huddle-sync").performClick()
            waitForText("sync: no_answer")
        }
        assertEquals(listOf("f1"), runBlocking { made.huddle.state.first().friends.map { it.id } })
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
    }
}
