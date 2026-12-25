@file:kotlin.jvm.JvmName("InteractionsShared")

package app.lyrify.stats

/** What an interaction was. Kept by its name in lower case ([codeOf]); a row of a kind this version does not know is left out. */
enum class InteractionKind {
    /** A search, at the moments Recent searches keeps one: the keyboard's search key, View all, or a result tapped. */
    SEARCH,

    /** A page opened: an album's, an artist's or a playlist's, or a song's Song info. */
    OPEN,

    /** The user turned to a song's lyrics: the player's cover turned over, Full screen, or the song sheet's Lyrics. */
    LYRICS,
}

/** What an interaction was about, by its name in lower case as [InteractionKind]. */
enum class TargetKind { SONG, ALBUM, ARTIST, FOLDER, PLAYLIST }

/**
 * What an interaction was about, by its [key] in the library: a song's path, an album's key, an artist's name, a
 * folder's path below its volume, a playlist's id.
 */
data class Target(val kind: TargetKind, val key: String)

/**
 * One interaction, at [at] (wall-clock millis), the phone [zoneOffsetMinutes] ahead of UTC then. [target]: the page or
 * the song, or a search's result tapped (none: a search left without one). [words]: a search's words as typed, trimmed;
 * none once the user removed that search from Recent searches.
 */
data class Interaction(val at: Long, val kind: InteractionKind, val zoneOffsetMinutes: Int?, val target: Target? = null, val words: String? = null)

/** The interaction log as Suggestions reads it ([StatsGraph.interactions]). */
interface InteractionsQuery {
    /** The interactions from [from] (inclusive) until [until] (exclusive), either end open, the oldest first; none when the log cannot be read. */
    suspend fun interactions(from: Long? = null, until: Long? = null): List<Interaction>
}

/** Where the screens note what the user does besides playing: Android's InteractionLog. */
interface InteractionsPort {
    /** A search for [words], with the [result] tapped (none: the search key or View all). Blank words are no search. */
    fun searched(words: String, result: Target? = null)

    /** A search removed from Recent searches: the words of every search of [words] are forgotten, the searches kept. */
    fun forget(words: String)

    /** The user turned to the lyrics of the song at [path]. */
    fun lyrics(path: String)
}

/** Nothing is noted: tests, and the iPhone till it keeps `plays.db`. */
object NoInteractions : InteractionsPort {
    override fun searched(words: String, result: Target?) = Unit
    override fun forget(words: String) = Unit
    override fun lyrics(path: String) = Unit
}

/**
 * An interaction as `plays.db` or a backup keeps it, read as leniently as [loggedPlayOf]: one without a time, or of a
 * kind this version does not know, is dropped; a target of a kind it does not know, or without its key, is none, and so
 * are blank words and a time zone out of range.
 */
@Suppress("LongParameterList")
fun interactionOf(at: Long?, kind: String?, zoneOffsetMinutes: Long?, target: String?, targetKey: String?, words: String?): Interaction? {
    if (at == null || at <= 0) return null
    val known = enumOf<InteractionKind>(kind) ?: return null
    val about = enumOf<TargetKind>(target)?.let { targetKind -> targetKey?.takeIf(String::isNotEmpty)?.let { Target(targetKind, it) } }
    return Interaction(at, known, zoneOffsetOf(zoneOffsetMinutes), about, words?.takeIf(String::isNotBlank))
}

/** An interaction as a row of [PlaysSchema.INTERACTIONS] has it ([interactionOf]). */
fun interactionOf(row: PlayRow): Interaction? =
    interactionOf(row.number("at"), row.text("kind"), row.number("zone_offset_min"), row.text("target"), row.text("target_key"), row.text("words"))
