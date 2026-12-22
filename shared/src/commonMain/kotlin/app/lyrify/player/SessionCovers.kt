@file:kotlin.jvm.JvmName("SessionCoversShared")

package app.lyrify.player

import kotlin.math.max

/** What a cover read found (SessionCovers): the song's own cover, or none, so the default cover shows. */
sealed interface CoverFound<out V : Any> {
    class Own<V : Any>(val cover: V) : CoverFound<V>

    data object NoArt : CoverFound<Nothing>
}

/** The largest halving of a [width] by [height] picture still at least [px] on its longer side; null for no size or no picture. */
fun coverSample(width: Int, height: Int, px: Int): Int? {
    val longest = max(width, height)
    if (px <= 0 || longest <= 0) return null
    var sample = 1
    while (sample <= Int.MAX_VALUE / 2 && longest / (sample * 2) >= px) sample *= 2
    return sample
}
