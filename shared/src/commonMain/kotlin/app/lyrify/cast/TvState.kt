package app.lyrify.cast

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Where KJB's music sounds, on the phone or on a TV, and what stands in its way there. The queue, the song playing, its
 * place and whether it plays are the player's, on a TV too; this says only what the player can't. A TV's name is for the
 * screen alone, never for a log: no toString holds it. A Camp is never on while the music is on a TV ([TvLeft.CAMP]).
 */
sealed interface TvState {
    /** The music is the phone's own player's: so too while a TV is being connected. */
    val onPhone: Boolean get() = this is Phone || this is Connecting

    /**
     * On the phone. [near] when a TV can be picked: on Wi-Fi or a cable, and nothing is searched for before the person taps. [left]
     * when a TV was left, or never got the music, without the person asking: till the phone starts to play again, but for a
     * Camp's own music, or a TV is picked.
     */
    data class Phone(val near: Boolean = false, val left: TvLeft? = null) : TvState

    /** The person picked a TV and it hasn't answered yet: the phone plays on as it did. */
    data class Connecting(val name: String?) : TvState {
        override fun toString(): String = "Connecting"
    }

    /**
     * On the TV, the phone silent. [stuck] while the song playing can't go on there: the player is paused on it, and nothing is
     * skipped. [fixed] while the TV's volume can't be moved from the phone.
     */
    data class On(val name: String?, val stuck: TvStuck? = null, val fixed: TvFixed? = null) : TvState {
        override fun toString(): String = "On($stuck)"
    }

    /**
     * The connection to the TV broke and may come back by itself: the phone stays silent, its place standing where the song
     * should have been as it broke. [On] again once it is back, else [Phone] with [TvLeft.LOST] after a bounded wait.
     */
    data class Lost(val name: String?) : TvState {
        override fun toString(): String = "Lost"
    }
}

/** How it came out that a TV's volume moves with its own remote alone. */
enum class TvFixed {
    /** The TV says so itself. */
    SAID,

    /** The volume keys were pressed, and it stood still. */
    FOUND,
}

/**
 * Why a TV was left without the person asking. Music that was on it waits on the phone, paused, till they play or pick a TV
 * again; music that never got there played on, on the phone, all the time.
 */
enum class TvLeft {
    /** The TV was picked, but no connection came about: nothing on the phone changed. */
    NOT_CONNECTED,

    /** The connection broke and stayed away, or the TV ended it (turned off, or left paused too long). */
    LOST,

    /** Something else is on the TV, or KJB's player there was closed: which of the two it doesn't always say. */
    TAKEN,

    /** The phone has no address on the home network that the TV could read songs from. */
    NO_HOME_NETWORK,

    /** A Camp is on: it plays on the phone only, so a TV picked meanwhile is let go of, and one playing as it began too. */
    CAMP,
}

/**
 * The song of the queue ([uid]) that doesn't play on the TV, and [why]. Play tries it again, Next goes on without it. [tries]
 * goes up each time Play was pressed and it is stuck again, so a screen can say it anew.
 */
data class TvStuck(val uid: Long, val why: TvTrouble, val tries: Int = 1)

enum class TvTrouble {
    /** The TV asked the phone for the song and then refused it: most often a kind of file it doesn't play. */
    CANT_PLAY,

    /** The TV never asked the phone for the song: something between the two keeps them apart (a guest network, a VPN). */
    CANT_REACH,

    /** The TV has said nothing of the song for longer than KJB waits, or didn't take it. */
    NO_ANSWER,

    /** The phone has no file of the song to give: gone, or still arriving. */
    NO_FILE,

    /**
     * A podcast or an audiobook, which plays on the phone only: never handed to the TV, its place kept. Play stays paused and
     * says so again ([TvStuck.tries]). Next goes on where the queue has one; an audiobook has none, there only the way back to the phone helps.
     */
    PHONE_ONLY,

    /** The TV took the song and broke it off, or doesn't say that it plays. It isn't stopped there: played on with its remote the song goes on. */
    TV_STOPPED,

    /** The TV plays the song, but tells neither its place nor its end, so nobody knows when the next one's turn is. It isn't stopped there either. */
    NO_END,
}

private val NEVER: StateFlow<Boolean> = MutableStateFlow(false)

/** The TV as the screens have it. Main thread. */
interface Tv {
    val state: StateFlow<TvState>

    /** The TV may be asking on its own screen whether this phone may play there, and waits for a yes. */
    val waitsForYes: StateFlow<Boolean> get() = NEVER

    /**
     * Back to the phone, paused at the TV's place, the TV's music stopped; an attempt to connect is given up, the phone
     * playing on. On [TvState.Lost] the TV can't be reached, so it may play on till the song's end. Nothing on [TvState.Phone].
     */
    fun leave()
}
