package app.lyrify.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ComposeUIViewController
import app.lyrify.huddle.Huddle
import app.lyrify.huddle.Invited
import app.lyrify.huddle.IosHuddleGraph
import kotlinx.coroutines.launch
import platform.UIKit.UIViewController

/**
 * Huddle's debug screen (design I2c-D6), the iPhone's Huddle until its tab replaces it (U2h): Swift shows it instead of
 * MainViewController in a debug build launched with -KJBHuddleDebug (KJBApp.swift). English inline, never in
 * composeResources. A step that did not go says why, as Huddle's log names it.
 */
@Suppress("FunctionName") // Swift calls it like a type, Compose Multiplatform's convention
fun HuddleDebugController(): UIViewController = ComposeUIViewController { HuddleDebug(IosHuddleGraph.graph().huddle) }

@Composable
internal fun HuddleDebug(huddle: Huddle) {
    val kept = huddle.state.collectAsState(null).value ?: return
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var invite by remember { mutableStateOf<String?>(null) }
    var said by remember { mutableStateOf("") }
    LaunchedEffect(kept.name) { name = kept.name.orEmpty() }
    LyrifyTheme {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.testTag("huddle-debug").safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Huddle debug", style = MaterialTheme.typography.titleLarge)
                LyrifyField(name, { name = it }, Modifier.testTag("huddle-name").fillMaxWidth(), label = "Your name")
                LyrifyButton("Save", { scope.launch { said = "name: ${if (huddle.setName(name)) "saved" else "not_saved"}" } }, Modifier.testTag("huddle-save"))
                LyrifyButton(
                    "Make invite",
                    {
                        scope.launch {
                            said = when (val made = huddle.invite(null)) {
                                is Invited.Link -> "invite: made".also { invite = made.text }
                                else -> "invite: ${made::class.simpleName}"
                            }
                        }
                    },
                    Modifier.testTag("huddle-invite"),
                )
                invite?.let { SelectionContainer { Text(it, Modifier.testTag("huddle-invite-code")) } }
                LyrifyField(code, { code = it }, Modifier.testTag("huddle-code").fillMaxWidth(), label = "Invite code")
                LyrifyButton("Join", { scope.launch { said = "join: ${huddle.parse(code)?.let { huddle.accept(it)::class.simpleName } ?: "NotACode"}" } }, Modifier.testTag("huddle-join"))
                LyrifyButton("Sync now", { scope.launch { said = "sync: ${if (huddle.sync()) "ok" else "no_answer"}" } }, Modifier.testTag("huddle-sync"))
                Text(said, Modifier.testTag("huddle-said"))
                if (kept.friends.isEmpty()) Text("No friends yet")
                // kept.plays holds each friend's latest play, now playing or the last one.
                kept.friends.forEach { friend -> Text("${friend.shownName}: ${kept.plays.firstOrNull { it.friend == friend.id }?.song?.title ?: "no play yet"}") }
            }
        }
    }
}
