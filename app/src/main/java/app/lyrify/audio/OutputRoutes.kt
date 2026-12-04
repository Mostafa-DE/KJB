package app.lyrify.audio

import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.media3.common.Player
import androidx.media3.session.MediaLibraryService
import app.lyrify.R
import app.lyrify.logFailures
import app.lyrify.player.PlaybackService
import app.lyrify.player.ServicePart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** The kinds of output an equalizer profile belongs to. Only Bluetooth outputs are told apart, by their name. */
enum class OutputKind { SPEAKER, WIRED, USB, BLUETOOTH, CAR, OTHER }

/**
 * The output a profile belongs to: its kind, plus the device name for Bluetooth ("Galaxy Buds"), never its address.
 * A Bluetooth output whose name the phone hides is plain Bluetooth: they then share one profile.
 */
data class OutputKey(val kind: OutputKind, val name: String? = null) {
    init {
        require(name == null || (kind == OutputKind.BLUETOOTH && name.isNotBlank() && name == name.trim())) { "only Bluetooth outputs are named" }
    }

    /** The stored form, `eq-profiles.json`'s key: "speaker", "bluetooth", "bluetooth:Galaxy Buds". */
    val id: String get() = kind.name.lowercase() + (name?.let { "$NAME_MARK$it" } ?: "")

    companion object {
        val SPEAKER: OutputKey = OutputKey(OutputKind.SPEAKER)

        private const val NAME_MARK: Char = ':'

        /** The output stored as [id]; null for one this version does not know. */
        fun parse(id: String): OutputKey? {
            val kind = OutputKind.entries.firstOrNull { it.name.lowercase() == id.substringBefore(NAME_MARK) } ?: return null
            if (NAME_MARK !in id) return OutputKey(kind)
            val name = id.substringAfter(NAME_MARK)
            return if (kind == OutputKind.BLUETOOTH && name.isNotBlank() && name == name.trim()) OutputKey(kind, name) else null
        }
    }
}

/** What KJB reads from an AudioDeviceInfo: its type and product name, never its address. A seam, so routing tests on the JVM. */
data class OutputDevice(val type: Int, val productName: String?)

fun AudioDeviceInfo.toOutputDevice(): OutputDevice = outputDevice(type, productName, Build.MODEL)

/**
 * What KJB reads of a device of [type] named [productName]: never its address. A Bluetooth output's name is hidden (it
 * shares the one Bluetooth profile) when it comes back as the phone's own model ([phoneModel]; AudioDeviceInfo
 * .getProductName falls back to it when the device's port has no name) or as an address, which is never stored.
 */
fun outputDevice(type: Int, productName: CharSequence?, phoneModel: String): OutputDevice {
    val name = productName?.toString()
    val hidden = type in BLUETOOTH_TYPES && name != null && (name.trim() == phoneModel.trim() || BLUETOOTH_ADDRESS.matches(name.trim()))
    return OutputDevice(type, name.takeUnless { hidden })
}

/** A Bluetooth address, also as the phone hides it from apps ("XX:XX:XX:XX:A1:B2"). */
private val BLUETOOTH_ADDRESS = Regex("""([0-9A-Fa-fXx]{2}[:-]){5}[0-9A-Fa-fXx]{2}""")

/** The Bluetooth outputs that play music; each is told apart by its name. */
private val BLUETOOTH_TYPES: Set<Int> = setOf(
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
    AudioDeviceInfo.TYPE_BLE_HEADSET,
    AudioDeviceInfo.TYPE_BLE_SPEAKER,
    AudioDeviceInfo.TYPE_BLE_BROADCAST,
    AudioDeviceInfo.TYPE_HEARING_AID,
)

/** The output [device] is, or null for one that never plays music (the earpiece, a call's Bluetooth link). */
fun outputKey(device: OutputDevice): OutputKey? = when (device.type) {
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE -> OutputKey.SPEAKER
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_AUX_LINE ->
        OutputKey(OutputKind.WIRED)
    AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY -> OutputKey(OutputKind.USB)
    in BLUETOOTH_TYPES -> OutputKey(OutputKind.BLUETOOTH, device.productName?.trim()?.takeIf { it.isNotEmpty() })
    // Android Automotive's own outputs; a phone in a car over Bluetooth is a Bluetooth output named after the car.
    AudioDeviceInfo.TYPE_BUS -> OutputKey(OutputKind.CAR)
    // Calls and the phone's internals: the earpiece, a call's Bluetooth link, telephony, screen capture, the FM radio.
    AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_TELEPHONY, AudioDeviceInfo.TYPE_REMOTE_SUBMIX,
    AudioDeviceInfo.TYPE_FM, AudioDeviceInfo.TYPE_UNKNOWN,
    -> null
    else -> OutputKey(OutputKind.OTHER)
}

/**
 * The output music most likely plays on among every output connected ([devices]), when the phone does not say: the
 * first by kind, Bluetooth, wired, USB, a car, anything else, then the speaker. With none, the speaker.
 */
fun currentOutput(devices: List<OutputDevice>): OutputKey {
    val outputs = devices.mapNotNull(::outputKey)
    return OUTPUT_PRIORITY.firstNotNullOfOrNull { kind -> outputs.firstOrNull { it.kind == kind } } ?: OutputKey.SPEAKER
}

private val OUTPUT_PRIORITY: List<OutputKind> =
    listOf(OutputKind.BLUETOOTH, OutputKind.WIRED, OutputKind.USB, OutputKind.CAR, OutputKind.OTHER, OutputKind.SPEAKER)

/**
 * The output music plays on: the phone says ([routed]), and the first of those that plays music is the answer, in the
 * phone's order. Below 12, or when it names none, the output is chosen by kind among every output connected
 * ([connected], read only then).
 */
fun musicOutput(routed: List<OutputDevice>, connected: () -> List<OutputDevice>): OutputKey =
    routed.firstNotNullOfOrNull(::outputKey) ?: currentOutput(connected())

/**
 * What the output is read for: the watch starting ([followOutputs]), a device came or went, any app's playback changed
 * (a song moved in the phone's output switcher, started, paused), KJB's player started playing, the equalizer screen
 * opened.
 */
enum class OutputCause { START, DEVICES, PLAYBACK, PLAY, SCREEN }

/**
 * What the phone says, read only when [chooseOutput] needs it: [routed], where it routes music (Android 13 and later);
 * [media], the device of each media playback, any app's, paused ones too (Android 12 and later); [connected], every
 * output connected.
 */
class OutputReads(val routed: () -> List<OutputDevice>, val media: () -> List<OutputDevice>, val connected: () -> List<OutputDevice>)

/**
 * The output music plays on after [cause], or null to keep the one playing: the table in the c9 lane report ("Round 3").
 * Android 13 and later, where the phone routes music; below 12, the first connected by kind. On 12 the phone does not
 * say whose each playback is, and KJB's paused, held or buffering track still names the device it last played on, so
 * the media's device counts only while KJB is [playing] ([mediaOutputs]). A Play keeps the output until the track's own
 * start; while the watch is [following], the equalizer screen keeps its output; not playing, a playback change keeps it,
 * and anything else ranks the connected outputs.
 */
fun chooseOutput(sdk: Int, cause: OutputCause, playing: Boolean, following: Boolean, phone: OutputReads): OutputKey? = when {
    sdk >= Build.VERSION_CODES.TIRAMISU -> musicOutput(phone.routed(), phone.connected)
    sdk < Build.VERSION_CODES.S -> currentOutput(phone.connected())
    cause == OutputCause.PLAY -> null
    cause == OutputCause.SCREEN && following -> null
    playing -> musicOutput(mediaOutputs(phone.media()), phone.connected)
    cause == OutputCause.PLAYBACK -> null
    else -> currentOutput(phone.connected())
}

/** [chooseOutput] as this phone reports it now. */
fun readOutput(audio: AudioManager, cause: OutputCause, playing: Boolean, following: Boolean): OutputKey? {
    val music = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
    val phone = OutputReads(
        routed = { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) audio.getAudioDevicesForAttributes(music).map { it.toOutputDevice() } else emptyList() },
        media = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                audio.activePlaybackConfigurations.filter { it.audioAttributes.usage == AudioAttributes.USAGE_MEDIA }.mapNotNull { it.audioDeviceInfo?.toOutputDevice() }
            } else {
                emptyList()
            }
        },
        connected = { audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.toOutputDevice() } },
    )
    return chooseOutput(Build.VERSION.SDK_INT, cause, playing, following, phone)
}

/**
 * On Android 12, the outputs the media playing now plays on ([playing], each playback's device): the phone does not say
 * whose each one is, so they count only while all are one output (media routing is the phone's, the same for every app);
 * on two outputs, none, and the ones connected decide.
 */
fun mediaOutputs(playing: List<OutputDevice>): List<OutputDevice> = playing.takeIf { it.mapNotNull(::outputKey).distinct().size <= 1 }.orEmpty()

/** The output's name, for "Now: …" and the toast: a Bluetooth device's own, else its kind's ([text] reads a string). */
fun outputLabel(output: OutputKey, text: (Int) -> String): String = output.name ?: text(
    when (output.kind) {
        OutputKind.SPEAKER -> R.string.eq_output_speaker
        OutputKind.WIRED -> R.string.eq_output_wired
        OutputKind.USB -> R.string.eq_output_usb
        OutputKind.BLUETOOTH -> R.string.eq_output_bluetooth
        OutputKind.CAR -> R.string.eq_output_car
        OutputKind.OTHER -> R.string.eq_output_other
    },
)

/** How long the devices must stay as they are before music counts as moved: a Bluetooth device comes in two or three events. */
const val OUTPUT_SETTLE_MS: Long = 700

/**
 * Follows the output music plays on ([read], null to keep it): at once at the start; at once after each of [routes] (a
 * playback change, or KJB starting to play); and after each of [events] (a device came or went) once the devices have
 * stayed as they are for [OUTPUT_SETTLE_MS]. Each switch plays that output's profile, which the chain glides to mid-song.
 * [announce] hears each switch after the first, when the equalizer is on for the output left or the one now playing;
 * between two outputs that both play unchanged it says nothing. [LiveEq.following] while it runs.
 */
suspend fun followOutputs(events: Flow<Unit>, routes: Flow<OutputCause>, read: (OutputCause) -> OutputKey?, live: LiveEq, announce: (OutputKey) -> Unit): Unit = coroutineScope {
    fun follow(cause: OutputCause) {
        val left = live.output.value
        val now = read(cause) ?: return
        if (!live.switchTo(now)) return
        val profiles = live.profiles.value ?: return
        if (profiles.profile(left).sound.enabled || profiles.profile(now).sound.enabled) announce(now)
    }
    live.following = true
    try {
        read(OutputCause.START)?.let(live::switchTo)
        // A route change never cuts a device event's settling short: other apps' playback changes come often.
        launch {
            events.collectLatest {
                delay(OUTPUT_SETTLE_MS)
                follow(OutputCause.DEVICES)
            }
        }
        routes.collect(::follow)
    } finally {
        live.following = false
    }
}

/**
 * The output watch, while the player runs: the phone's device events (AudioDeviceCallback), and every change of what
 * plays where (AudioPlaybackCallback: a song moved in the phone's output switcher, between outputs that stay connected,
 * brings no device event) and each start of playing go to [followOutputs], whose switches show "Equalizer: Galaxy Buds"
 * as the phone's own toast, as the output mostly changes while KJB is not on screen. When the player stops, profiles a
 * failed write left unsaved are written ([LiveEq.flush]). Logs nothing.
 */
class OutputRoutesPart : ServicePart {
    private var onStop: () -> Unit = {}

    override fun start(service: PlaybackService, session: MediaLibraryService.MediaLibrarySession) {
        val context = service.applicationContext
        val audio = context.getSystemService(AudioManager::class.java)
        val live = LiveEq.of(context)
        val events = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        val routes = MutableSharedFlow<OutputCause>(extraBufferCapacity = 2, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        val devices = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                events.tryEmit(Unit)
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                events.tryEmit(Unit)
            }
        }
        val moved = object : AudioManager.AudioPlaybackCallback() {
            override fun onPlaybackConfigChanged(configs: List<AudioPlaybackConfiguration>?) {
                routes.tryEmit(OutputCause.PLAYBACK)
            }
        }
        val playing = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) routes.tryEmit(OutputCause.PLAY)
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + logFailures)
        scope.launch {
            followOutputs(events, routes, { cause -> readOutput(audio, cause, service.playbackEngine.isPlaying, following = true) }, live) { output ->
                Toast.makeText(context, context.getString(R.string.eq_switched, outputLabel(output) { context.getString(it) }), Toast.LENGTH_SHORT).show()
            }
        }
        val main = Handler(Looper.getMainLooper())
        audio.registerAudioDeviceCallback(devices, main)
        audio.registerAudioPlaybackCallback(moved, main)
        session.player.addListener(playing)
        onStop = {
            audio.unregisterAudioDeviceCallback(devices)
            audio.unregisterAudioPlaybackCallback(moved)
            session.player.removeListener(playing)
            scope.cancel()
            live.flush()
        }
    }

    override fun stop() = onStop()
}
