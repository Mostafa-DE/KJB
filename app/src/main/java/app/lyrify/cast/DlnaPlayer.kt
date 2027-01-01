package app.lyrify.cast

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** What a player says of itself: its [state] (PLAYING, STOPPED...), whether it speaks of an error, whose song it has, where in it and how long it finds it; null where it doesn't say. */
class DlnaLook(val state: String, val failed: Boolean = false, val url: String? = null, val positionMs: Long? = null, val durationMs: Long? = null) {
    companion object {
        val STOPPED = setOf("STOPPED", "NO_MEDIA_PRESENT")
    }
}

/**
 * Tells [device] what to do. Every call throws [IOException], a [DlnaFailure] with the device's own code when it said no,
 * and ends at once with its coroutine; [log] gets each but the looks, [volume] and [muted], by its name, code and time. [clock]
 * counts milliseconds, also while the phone sleeps. All is called on one thread, [stop] and [pause] also while a [start] is under way.
 */
class DlnaPlayer(private val http: DlnaHttp, private val device: DlnaDevice, private val clock: () -> Long, private val log: (String) -> Unit) {
    /** What tells the [watch] of a change holds it with the command itself, so no look comes between the two. Stop and Pause never wait for it. */
    private val turn = Mutex()

    @Volatile
    private var watch: DlnaWatch? = null

    /** Where the song is still to go, as the TV refused it while it loaded. */
    @Volatile
    private var later: Long? = null

    /** How often KJB itself stopped and paused, for what is under way meanwhile. */
    private val stops = AtomicInteger()
    private val pauses = AtomicInteger()

    /** How many of those the TV has not yet answered. */
    private val underWay = MutableStateFlow(0)

    /** How often the person pressed Play after a pause. */
    private val plays = AtomicInteger()

    /** The MIME types it says it takes. Only a hint: many take more, and some less. */
    suspend fun types(): Set<String> = tell(device.connections, "GetProtocolInfo", instance = false)["Sink"].orEmpty().split(',')
        .mapNotNull { it.split(':').getOrNull(2)?.substringBefore(';')?.trim()?.lowercase()?.ifEmpty { null } }.toSet()

    /**
     * [song] in place of what it had, playing from [positionMs], or from its start where the TV can't jump. The TV is
     * stopped first and its silence waited for, so what it says after that is of this song; false when it never fell
     * silent. Waits long, as some TVs first ask on the screen. A [stop], a [pause] or a newer start gives it up: the TV
     * ends silent, and this throws a [DlnaFailure] that is [DlnaWhy.GIVEN_UP]; any other [IOException] is the TV's failure.
     *
     * The caller cancels a start under way for a newer one alone, but for that always, also after a stop or a pause: the
     * newer one stops the TV itself. And before the start that follows an end of [see] it looks once more whether anybody
     * still wants music, as a stop before this call is not known here.
     */
    suspend fun start(song: TvSong, positionMs: Long): Boolean {
        // It stops whatever is under way, a start before it too.
        val stopped = stops.incrementAndGet()
        val paused = pauses.get()
        val wanted = { stops.get() == stopped && pauses.get() == paused }
        return turn.withLock {
            if (!wanted()) throw DlnaFailure(DlnaWhy.GIVEN_UP)
            watch = null
            later = null
            // An old one would land on the new song.
            withTimeoutOrNull(LIMIT_MS) { underWay.first { it == 0 } }
            val silent = silence()
            if (!wanted()) throw DlnaFailure(DlnaWhy.GIVEN_UP)
            asLongAs(wanted) { tell(device.transport, "SetAVTransportURI", "CurrentURI" to song.url, "CurrentURIMetaData" to didl(song), limitMs = YES_MS) }
            asLongAs(wanted) {
                try {
                    tell(device.transport, "Play", "Speed" to "1", limitMs = YES_MS)
                } catch (e: IOException) {
                    // One that says yes after this plays on, unwatched.
                    if (wanted() && e.unanswered) stopAgain()
                    throw e
                }
            }
            val watch = DlnaWatch(song.url, song.durationMs, silent, clock())
            asLongAs(wanted) {
                if (positionMs > 0 && !jumped(watch, positionMs)) later = positionMs
                this.watch = watch
            }
            silent
        }
    }

    /** Stops the TV; whether it then said within [SILENCE_MS] that it is stopped. Throws only for one that can't be reached at all. */
    private suspend fun silence(): Boolean {
        try {
            tell(device.transport, "Stop")
        } catch (e: ConnectException) {
            throw e
        } catch (_: IOException) {
            // Some refuse it when nothing plays.
        }
        val began = clock()
        val silent = withTimeoutOrNull(SILENCE_MS) {
            while (true) {
                val state = try {
                    tell(device.transport, "GetTransportInfo", told = false)["CurrentTransportState"]
                } catch (_: IOException) {
                    null
                }
                if (state in DlnaLook.STOPPED) break
                delay(250)
            }
            true
        } ?: false
        log("cast: ${if (silent) "silent" else "not silent"} after ${clock() - began} ms")
        return silent
    }

    /** Does [command]. Where that is no longer [wanted] after it, the TV is stopped once more, as a Play may have got through, and this throws. */
    private suspend fun asLongAs(wanted: () -> Boolean, command: suspend () -> Unit) {
        try {
            command()
        } catch (e: IOException) {
            if (wanted()) throw e
        }
        if (wanted()) return
        watch = null
        later = null
        stopAgain()
        throw DlnaFailure(DlnaWhy.GIVEN_UP)
    }

    private suspend fun stopAgain() {
        try {
            tell(device.transport, "Stop")
        } catch (_: IOException) {
            // Its caller hears of the failure before it.
        }
    }

    /**
     * Plays on after a pause; a later [pause] or [stop] wins as in [start]. False, and nothing is sent, when no song of
     * KJB's is on, as after a start given up, a stop or an end: then [start] it, at its place. Also one that the TV
     * refuses ends the time in which a [pause] without an answer still counts.
     */
    suspend fun play(): Boolean {
        val stopped = stops.get()
        val paused = pauses.get()
        val played = plays.incrementAndGet()
        turn.withLock {
            if (stops.get() != stopped || pauses.get() != paused) throw DlnaFailure(DlnaWhy.GIVEN_UP)
            val watch = watch?.takeIf { it.ended == null } ?: return false
            watch.playPressed()
            try {
                asLongAs({ stops.get() == stopped }) { tell(device.transport, "Play", "Speed" to "1", limitMs = YES_MS) }
                if (pauses.get() == paused) watch.resumed(clock())
            } finally {
                // Also when the Play failed: it may have got through.
                if (stops.get() == stopped && pauses.get() != paused) sendPause(watch, played)
            }
            return true
        }
    }

    /** Gives up a [start] under way, whatever the TV answers here. No [see] until this is over: a look in between that says PLAYING can undo the press. */
    suspend fun pause() {
        pauses.incrementAndGet()
        later = null
        val watch = watch
        watch?.pressed(clock())
        sendPause(watch, plays.get())
    }

    /** Also tells [watch] what came of it, unless the person pressed Play since: [plays] is then no longer [played]. */
    private suspend fun sendPause(watch: DlnaWatch?, played: Int) {
        try {
            own("Pause")
        } catch (e: IOException) {
            if (e.unanswered && plays.get() == played) watch?.pauseUnanswered(clock())
            throw e
        }
        // The TV may have said meanwhile that it still plays.
        if (plays.get() == played) watch?.pressed(clock())
    }

    /** Whether the TV may have heard the command that failed all the same. */
    private val IOException.unanswered get() = this !is ConnectException && (this as? DlnaFailure)?.why != DlnaWhy.REFUSED

    /**
     * Wins over all that is under way, and [see] tells no end of the song any more. A [start] under way is not to be
     * cancelled for it, nor for a [pause]: it ends by itself, and only so can it stop what the TV begins late.
     */
    suspend fun stop() {
        stops.incrementAndGet()
        watch = null
        later = null
        own("Stop")
    }

    /** [action] in [LIMIT_MS] in all, as the next song waits no longer for it. */
    private suspend fun own(action: String) {
        underWay.update { it + 1 }
        try {
            tell(device.transport, action, inAll = true)
        } finally {
            underWay.update { it - 1 }
        }
    }

    /** False, and nothing is sent, when no song of KJB's is on, as in [play]. One the TV refuses while the song loads is tried again once it plays. */
    suspend fun seek(positionMs: Long): Boolean {
        val stopped = stops.get()
        turn.withLock {
            if (stops.get() != stopped) throw DlnaFailure(DlnaWhy.GIVEN_UP)
            val watch = watch?.takeIf { it.ended == null } ?: return false
            later = null
            asLongAs({ stops.get() == stopped }) {
                try {
                    jump(positionMs)
                    watch.moved(positionMs, clock())
                } catch (e: DlnaFailure) {
                    if (e.why != DlnaWhy.REFUSED || watch.sounds || watch.settled(clock())) throw e
                    later = positionMs
                }
            }
            return true
        }
    }

    /** Whether the TV went to [positionMs]. */
    private suspend fun jumped(watch: DlnaWatch, positionMs: Long): Boolean = try {
        jump(positionMs)
        watch.moved(positionMs, clock())
        true
    } catch (_: IOException) {
        false
    }

    private suspend fun jump(positionMs: Long) {
        tell(device.transport, "Seek", "Unit" to "REL_TIME", "Target" to clock(positionMs))
    }

    /** Up to [DlnaDevice.loudest]. */
    suspend fun volume(): Int = tell(device.rendering, "GetVolume", "Channel" to "Master", told = false)["CurrentVolume"]?.toIntOrNull() ?: throw DlnaFailure(DlnaWhy.NO_XML)

    suspend fun setVolume(volume: Int) {
        tell(device.rendering, "SetVolume", "Channel" to "Master", "DesiredVolume" to "${volume.coerceIn(0, device.loudest)}")
    }

    suspend fun muted(): Boolean = when (tell(device.rendering, "GetMute", "Channel" to "Master", told = false)["CurrentMute"]?.trim()?.lowercase()) {
        "1", "true", "yes" -> true
        "0", "false", "no" -> false
        else -> throw DlnaFailure(DlnaWhy.NO_XML)
    }

    suspend fun unmute() {
        tell(device.rendering, "SetMute", "Channel" to "Master", "DesiredMute" to "0")
    }

    /** Where the song [start] began is, also while the TV doesn't tell, and where it was once [see] told an end; null when there is none. */
    val place: Long? get() = watch?.place

    /**
     * What the TV says now, null when it gave no answer, and what KJB does next about the song [start] began: each told
     * once, and nothing after KJB's own [stop]. Asked about once a second, also after an end that isn't [DlnaEnd.NEXT], as
     * the song may come [DlnaEnd.BACK].
     */
    suspend fun see(): Pair<DlnaLook?, DlnaEnd?> = turn.withLock {
        val watch = watch
        val asked = clock()
        val look = try {
            look()
        } catch (_: IOException) {
            null
        }
        if (watch == null || this.watch !== watch) return look to null
        val end = watch.see(look, clock(), asked)
        val positionMs = later
        val tooLate = watch.settled(clock()) || look?.state == "PAUSED_PLAYBACK"
        if (end == null && positionMs != null && (look?.state == "PLAYING" && watch.sounds || tooLate)) {
            later = null
            if (tooLate || !jumped(watch, positionMs)) log("cast: the song plays from its start")
        }
        look to end
    }

    /** Without the song and the place when the TV doesn't tell them. */
    private suspend fun look(): DlnaLook {
        val transport = tell(device.transport, "GetTransportInfo", told = false)
        val position = try {
            tell(device.transport, "GetPositionInfo", told = false)
        } catch (_: IOException) {
            emptyMap()
        }
        return DlnaLook(
            transport["CurrentTransportState"].orEmpty(),
            transport["CurrentTransportStatus"] == "ERROR_OCCURRED",
            position["TrackURI"]?.take(MAX_URL_CHARS)?.takeIf { it.isNotEmpty() && it != "NOT_IMPLEMENTED" },
            position["RelTime"]?.let(::millis),
            position["TrackDuration"]?.let(::millis),
        )
    }

    /** What [action] of [service] answers, by its names, within [limitMs]; that is without the time to connect unless it is [inAll]. */
    private suspend fun tell(
        service: DlnaService?,
        action: String,
        vararg values: Pair<String, String>,
        instance: Boolean = true,
        limitMs: Long = LIMIT_MS,
        inAll: Boolean = false,
        told: Boolean = true,
    ): Map<String, String> {
        if (service == null) throw DlnaFailure(DlnaWhy.NO_SERVICE)
        val said = (if (instance) listOf("InstanceID" to "0") else emptyList()) + values
        val post = """<?xml version="1.0" encoding="utf-8"?>""" +
            """<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body>""" +
            """<u:$action xmlns:u="${service.type}">${said.joinToString("") { (name, value) -> tag(name, value) }}</u:$action></s:Body></s:Envelope>"""
        val began = System.nanoTime()
        fun took() = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began)
        suspend fun ask() = http.ask(service.control, mapOf("Content-Type" to "text/xml; charset=\"utf-8\"", "SOAPACTION" to "\"${service.type}#$action\""), post, limitMs)
        try {
            val answer = if (inAll) withTimeoutOrNull(limitMs) { ask() } ?: throw SocketTimeoutException() else ask()
            // UPnP says no with a 500, whose body has the reason.
            if (answer.status != 200 && answer.status != 500) throw DlnaFailure(DlnaWhy.STATUS, answer.status)
            val body = withContext(Dispatchers.Default) { DlnaXml.of(withoutTrack(String(answer.body))) }.child("Body") ?: throw DlnaFailure(DlnaWhy.NO_XML)
            body.child("Fault")?.let { throw DlnaFailure(DlnaWhy.REFUSED, it.all("errorCode").firstOrNull()?.text?.toIntOrNull()) }
            val answered = body.child("${action}Response")?.takeIf { answer.status == 200 } ?: throw DlnaFailure(DlnaWhy.STATUS, answer.status)
            if (told) log("cast: $action done, ${took()} ms")
            return answered.children.associate { it.name to it.text }
        } catch (e: IOException) {
            if (told) log("cast: $action failed, ${took()} ms, ${e.inShort}")
            throw e
        }
    }

    companion object {
        private const val LIMIT_MS = 5_000L
        private const val YES_MS = 30_000L
        private const val SILENCE_MS = 4_000L
        private const val TRACK_END = "</TrackMetaData>"

        /** So that a message goes out at once, however slowly the TV reads. */
        private const val MAX_TEXT_CHARS = 300

        /** The watch looks through it in every look. */
        private const val MAX_URL_CHARS = 2_048
        private val CLOCK = Regex("""\+?(\d{1,4}):(\d{1,2}):(\d{1,2})(?:\.(\d{1,3})\d*)?""")

        /** What DLNA wants beside a type: jumps by bytes work (OP=01), sent as it is (CI=0), streamed (the flags). */
        private const val DLNA = "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"

        /** [answer] without the song's own words, which some TVs put in unescaped; nobody reads them. */
        private fun withoutTrack(answer: String): String {
            val from = answer.indexOf("<TrackMetaData")
            val end = answer.lastIndexOf(TRACK_END)
            return if (from in 0..<end) answer.removeRange(from, end + TRACK_END.length) else answer
        }

        /** [song] in UPnP's own words (DIDL-Lite); it is escaped once more on its way into the message. */
        private fun didl(song: TvSong): String =
            """<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" """ +
                """xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/" xmlns:dlna="urn:schemas-dlna-org:metadata-1-0/"><item id="1" parentID="0" restricted="1">""" +
                tag("dc:title", short(song.title)) + song.artist?.let { tag("dc:creator", short(it)) + tag("upnp:artist", short(it)) }.orEmpty() +
                song.album?.let { tag("upnp:album", short(it)) }.orEmpty() +
                song.cover?.let { """<upnp:albumArtURI dlna:profileID="JPEG_SM">${escaped(it)}</upnp:albumArtURI>""" }.orEmpty() +
                tag("upnp:class", "object.item.audioItem.musicTrack") +
                """<res protocolInfo="http-get:*:${escaped(song.type)}:$DLNA"${song.durationMs?.let { """ duration="${clock(it)}.${"%03d".format(Locale.ROOT, it % 1000)}"""" }.orEmpty()}>""" +
                "${escaped(song.url)}</res></item></DIDL-Lite>"

        /** Never half a character at its end. */
        private fun short(text: String) = text.take(MAX_TEXT_CHARS).trimEnd { it.isHighSurrogate() }

        private fun tag(name: String, value: String) = "<$name>${escaped(value)}</$name>"

        /** [text] as it stands between two tags or in quotes; what XML can't say at all is left out. */
        internal fun escaped(text: String): String = buildString {
            for (char in text) when (char) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                '\t', '\n', '\r' -> append(char)
                else -> if (char >= ' ' && char != '\uFFFE' && char != '\uFFFF') append(char)
            }
        }

        /** [ms] as UPnP writes a time, in whole seconds. */
        internal fun clock(ms: Long): String = "%d:%02d:%02d".format(Locale.ROOT, ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60)

        /** The ms of a time as UPnP writes it; null for NOT_IMPLEMENTED and the like. */
        internal fun millis(clock: String): Long? {
            val (hours, minutes, seconds, part) = CLOCK.matchEntire(clock)?.destructured ?: return null
            return ((hours.toLong() * 60 + minutes.toLong()) * 60 + seconds.toLong()) * 1000 + part.padEnd(3, '0').toLong()
        }
    }
}
