@file:kotlin.jvm.JvmName("LedgerShared")

package app.lyrify.data

import kotlinx.serialization.Serializable

/** What happened to a track's lyrics. */
@Serializable
enum class LyricsStatus {
    /** KJB wrote a synced `.lrc`. */
    SYNCED,

    /**
     * A `.lrc` with timed lines was already there (or one from before 3.0, which may hold plain lyrics until it is read
     * again); KJB never touches it.
     */
    EXISTING,

    /** A `.lrc` without timed lines (plain lyrics) was already there; KJB never touches it. */
    EXISTING_PLAIN,

    /** LRCLIB has untimed lyrics only (kept for v2). */
    PLAIN_ONLY,
    NOT_FOUND,
    INSTRUMENTAL,

    /** LRCLIB has synced lyrics, but only for a version of another length. */
    DURATION_MISMATCH,

    /** LRCLIB could not be asked (overloaded, offline) or the file could not be written. */
    ERROR,

    /**
     * Neither the tags nor the file name name an artist, so nothing is written by itself (a title alone could match any
     * song), and a search by title found nothing to offer.
     */
    UNIDENTIFIED,

    /**
     * Nothing could be written by itself, but LRCLIB may have the song: [LedgerEntry.candidates] wait for the user to
     * pick one (or none) in the app. The AI leaves the song alone meanwhile.
     */
    NEEDS_CHECK,

    /** The user removed lyrics KJB wrote. Never added again automatically. */
    REMOVED,

    /**
     * KJB is creating the `.lrc`; the entry holds its text, hash and size. Still there later
     * only if the app died meanwhile: the file then decides what happened (see LyricsPipeline).
     */
    WRITING,

    /** No lyrics were known: the on-device AI wrote down what it heard, and KJB wrote the `.lrc`. */
    AI_TRANSCRIBED,

    /** The on-device AI timed LRCLIB's plain lyrics, and KJB wrote the `.lrc`. */
    AI_ALIGNED,

    /** The AI heard (almost) no singing: nothing written. */
    AI_INSTRUMENTAL,

    /** The AI's lyrics were not good enough to write; [LedgerEntry.agreement] says how close the timing came. */
    AI_REJECTED,

    /** The AI could not run on this song; it tries again later ([LedgerEntry.aiRetryAt]). */
    AI_FAILED,
    ;

    /** KJB wrote the `.lrc` (LRCLIB's lyrics or the AI's): the user can remove it while it is unchanged. */
    val written: Boolean get() = this == SYNCED || this == AI_TRANSCRIBED || this == AI_ALIGNED

    /** One of the AI's statuses: what the on-device AI made of the song. */
    val byAi: Boolean get() = this == AI_TRANSCRIBED || this == AI_ALIGNED || this == AI_INSTRUMENTAL || this == AI_REJECTED || this == AI_FAILED

    /** LRCLIB had no lyrics to write and the AI has not settled the song (a failed run is tried again): the AI may try it. */
    val waitsForAi: Boolean get() = this == PLAIN_ONLY || this == NOT_FOUND || this == AI_FAILED
}
