@file:kotlin.jvm.JvmName("SessionCoversShared")

package app.lyrify.player

/** What a cover read found (SessionCovers): the song's own cover, or none, so the default cover shows. */
sealed interface CoverFound<out V : Any> {
    class Own<V : Any>(val cover: V) : CoverFound<V>

    data object NoArt : CoverFound<Nothing>
}
