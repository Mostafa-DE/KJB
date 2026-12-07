package app.lyrify.spike

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ComposeUIViewController
import kotlinx.coroutines.launch
import platform.CoreAudioTypes.kAudioFormatLinearPCM
import platform.AVFAudio.AVFormatIDKey
import platform.AVFAudio.AVLinearPCMBitDepthKey
import platform.AVFAudio.AVNumberOfChannelsKey
import platform.AVFAudio.AVSampleRateKey
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.UIKit.UIViewController

/** The spike's one engine, socket and session, made once for the app's life. */
private object Spike {
    val engine = SpikeEngine().apply { onSongStart = { Report.add("player", "song $it starts") } }
    val socket = SpikeSocket()
    val session = SpikeSession(engine, socket)
    var gapless = true
    val picker = SongPicker { songs ->
        Report.add("player", "${songs.size} songs, gapless $gapless")
        session.serverOffsetMs = null
        engine.play(songs, gapless)
    }
}

/** The screen SwiftUI shows (iosApp/Sources/SpikeApp.swift). */
@Suppress("FunctionName")
fun MainViewController(): UIViewController = ComposeUIViewController { SpikeScreen() }

/** Every phone check of design.md 4.1 as buttons; each writes its result lines to [Report]. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpikeScreen() {
    val scope = rememberCoroutineScope()
    val lines by Report.lines.collectAsState()
    val heard by SpikeSession.heard.collectAsState()
    var gapless by remember { mutableStateOf(true) }
    var host by remember { mutableStateOf("kjb-huddle.up.railway.app") }
    LaunchedEffect(Unit) {
        Spike.session.activate()
        Report.add("engine", Spike.engine.start() ?: "running")
        Spike.session.latency()
    }
    MaterialTheme {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("KJB iPhone spike (i0). Heard at ${heard.toLong()} ms")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(onClick = {
                        scope.launch {
                            GOLDEN_SETS.forEach { set ->
                                SpikeCrypto.check(set).forEach { (name, pass) -> Report.add("crypto", "${if (pass) "PASS" else "FAIL"} $name") }
                            }
                        }
                    }) { Text("Crypto") }
                    Button(onClick = {
                        val (mode, found) = lyricsIndexCheck(NSTemporaryDirectory() + "lyrics-spike.db")
                        Report.add("lyrics", "journal $mode, found $found")
                    }) { Text("Lyrics index") }
                    Button(onClick = { Spike.session.latency() }) { Text("Latency") }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Gapless")
                    Switch(checked = gapless, onCheckedChange = { gapless = it; Spike.gapless = it })
                    Button(onClick = { Spike.picker.pickAlbum() }) { Text("Album from Files") }
                    Button(onClick = { Spike.picker.pickMusicItem() }) { Text("Music app song") }
                    Button(onClick = {
                        val url = NSURL.fileURLWithPath(NSTemporaryDirectory() + "clicks.caf")
                        val settings = mapOf<Any?, Any>(AVFormatIDKey to kAudioFormatLinearPCM.toInt(), AVSampleRateKey to 48_000.0, AVNumberOfChannelsKey to 2, AVLinearPCMBitDepthKey to 16)
                        val error = SpikeEngine.writeTone(url, settings, 48_000.0, 0, 48_000 * 60, 1_000.0, pulse = true)
                        Report.add("player", error ?: "click track, 1 minute")
                        if (error == null) scope.launch { Spike.session.playOnServerTime(url, host) }
                    }) { Text("Click track on server time") }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(onClick = { Spike.engine.pause(); Report.add("player", "paused") }) { Text("Pause") }
                    Button(onClick = { Spike.engine.resume(); Report.add("player", "playing") }) { Text("Play") }
                    listOf(0.98f, 1f, 1.04f).forEach { rate ->
                        Button(onClick = { Spike.engine.setRate(rate); Report.add("player", "rate $rate") }) { Text("$rate") }
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    HoldStep.entries.forEach { step -> Button(onClick = { Spike.session.holdStarted(step) }) { Text("Hold $step") } }
                    Button(onClick = { Spike.session.holdEnded() }) { Text("End hold") }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(host, onValueChange = { host = it }, label = { Text("Huddle host") })
                    Button(onClick = { Spike.socket.open(host) }) { Text("Socket open") }
                    Button(onClick = { Spike.socket.close() }) { Text("Close") }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(onClick = { Report.copy() }) { Text("Copy report") }
                    Button(onClick = { Report.save() }) { Text("Save to Files") }
                }
                LazyColumn(Modifier.fillMaxSize()) {
                    items(lines.takeLast(300).reversed()) { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
    }
}
