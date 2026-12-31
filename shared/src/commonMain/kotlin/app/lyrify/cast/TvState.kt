package app.lyrify.cast

import kotlinx.coroutines.flow.StateFlow

/**
 * Where KJB's music sounds, on the phone or on a TV, and what stands in its way there. The queue, the song playing, its
 * place and whether it plays are the player's, on a TV too; this says only what the player can't. A TV's name is for the
 * screen alone, never for a log.
 */
sealed interface TvState {
    /** The music is the phone's own player's: so too while a TV is being connected. */
    val onPhone: Boolean get() = this is Phone || this is Connecting

    /**
     * On the phone. A TV is [near] and can be picked, as far as KJB looks for one ([Tv.look]). [left] when the music came back
     * from a TV, or never got there, without the person asking: it waits paused, till they play or pick a TV again.
     */
    data class Phone(val near: Boolean = false, val left: TvLeft? = null) : TvState

    /** The person picked a TV and it hasn't answered yet: the phone plays on as it did. */
    data class Connecting(val name: String?) : TvState

    /** On the TV, the phone silent. [stuck] while the song playing can't go on there: the player is paused on it, and nothing is skipped. */
    data class On(val name: String?, val stuck: TvStuck? = null) : TvState

    /**
     * The connection to the TV broke and may come back by itself: the phone stays silent, its place standing where the TV
     * was last heard of. [On] again once it is back, else [Phone] with [TvLeft.LOST] after a bounded wait.
     */
    data class Lost(val name: String?) : TvState
}

/** Why the music is the phone's again without the person asking. */
enum class TvLeft {
    /** The TV was picked, but no connection came about. */
    NOT_CONNECTED,

    /** The connection broke and stayed away, or the TV ended it (turned off, or left paused too long). */
    LOST,

    /** Somebody else put something of their own on the TV. */
    TAKEN,

    /** The phone has no address on the home network that the TV could read songs from. */
    NO_HOME_NETWORK,
}

/** The song of the queue ([uid]) that doesn't play on the TV, and [why]. Play tries it again, Next goes on without it. */
data class TvStuck(val uid: Long, val why: TvTrouble)

enum class TvTrouble {
    /** The TV asked the phone for the song and then refused it: most often a kind of file it doesn't play. */
    CANT_PLAY,

    /** The TV never asked the phone for the song: something between the two keeps them apart (a guest network, a VPN). */
    CANT_REACH,

    /** The TV has said nothing of the song for longer than KJB waits. */
    NO_ANSWER,

    /** A podcast or an audiobook, which plays on the phone only: never handed to the TV, its place kept. Back on the phone, Play goes on with it. */
    PHONE_ONLY,
}

/** The TV as the screens have it. Main thread. */
interface Tv {
    val state: StateFlow<TvState>

    /**
     * Whether a screen shows the sign for a TV now: KJB looks for TVs only while one does ([on]), and nothing for casting is
     * started before the first time. A TV connected stays so when nobody looks.
     */
    fun look(on: Boolean)

    /** Back to the phone, paused at the TV's place, the TV's music stopped; an attempt to connect is given up. Nothing on [TvState.Phone]. */
    fun leave()
}
