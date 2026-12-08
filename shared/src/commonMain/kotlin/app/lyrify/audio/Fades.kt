package app.lyrify.audio

import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin

// Crossfade's pure rules, shared by the Android engine (CrossfadeEngine.kt) and Camp: the equal-power curves, the ramps
// over them, and when a natural fade is planned.

/** The fade of a song changed by hand (Next, Previous, a tap in the queue), and of a seek during a fade. */
const val SHORT_FADE_MS: Long = 300

/** The next song is loaded on the second player this long before its fade starts. */
const val PREPARE_LEAD_MS: Long = 5_000

/** The song a Next by hand goes to waits on the second player once the music has played this long: no tap makes a player. */
const val NEXT_READY_AFTER_MS: Long = 1_000

/**
 * While crossfade is on, a player holds the song it plays and the next ones, this many in all, never the queue (a queue
 * this long or shorter is held whole): a Next hands a player a few songs, not thousands, and a song shorter than the main
 * thread's delay still finds the one after it.
 */
const val SONGS_HELD: Int = 3

/** How often the gains step during a fade, and the longest wait between looks while a song plays. */
const val FADE_STEP_MS: Long = 25
const val LOOK_EVERY_MS: Long = 1_000

/** A fade paused this long is finished, so two paused players are not kept. */
const val FROZEN_FADE_MS: Long = 60_000

private const val HALF_PI: Float = (PI / 2).toFloat()

/**
 * A song this close to its end (in time) may have its last samples read already, ExoPlayer on to the next song (its
 * audio track buffer, up to 750 ms, and the decoder's): pause-at-end set then flushes the player, a stutter.
 */
const val READS_AHEAD_MS: Long = 1_000
const val MIN_SPEED: Float = 0.1f

/** The song coming in at [share] (0 to 1) of a fade. Equal power: with [fadeOutGain] the squares add up to 1. */
fun fadeInGain(share: Float): Float = sin(share.coerceIn(0f, 1f) * HALF_PI).coerceIn(0f, 1f)

/** The song going out at [share] of a fade. */
fun fadeOutGain(share: Float): Float = cos(share.coerceIn(0f, 1f) * HALF_PI).coerceIn(0f, 1f)

/**
 * A gain moving [up] to full or down to silence over [lengthMs] of play ([playedMs] so far), on the equal-power curve
 * from where it stood ([fromGain]): from silence or from full it is [fadeInGain] or [fadeOutGain] exactly, and a fade
 * shortened part way (a seek, a skip) goes on from its gain without a jump.
 */
data class Ramp(val up: Boolean, val lengthMs: Long, val fromGain: Float = if (up) 0f else 1f, val playedMs: Long = 0) {
    val gain: Float
        get() {
            val share = if (lengthMs <= 0) 1f else (playedMs.toFloat() / lengthMs).coerceIn(0f, 1f)
            val from = fromGain.coerceIn(0f, 1f)
            val gain = if (up) {
                val start = asin(from)
                sin(start + share * (HALF_PI - start))
            } else {
                val start = acos(from)
                cos(start + share * (HALF_PI - start))
            }
            return gain.coerceIn(0f, 1f)
        }

    val done: Boolean get() = playedMs >= lengthMs

    /** [ms] more of play. */
    fun played(ms: Long): Ramp = copy(playedMs = (playedMs + ms).coerceAtMost(lengthMs))
}

/**
 * How long, in time, a song [outMs] long playing at [outSpeed] fades into one that plays [inMs] (null: not known yet) at
 * [inSpeed]: "Crossfade", at most half of either song as each one plays, since the fade runs on the clock.
 */
fun naturalFadeMs(crossfadeMs: Long, outMs: Long, outSpeed: Float, inMs: Long?, inSpeed: Float): Long {
    val inPart = inMs ?: outMs
    if (crossfadeMs <= 0 || outMs <= 0 || inPart <= 0) return 0
    return minOf(crossfadeMs.toFloat(), outMs / 2 / outSpeed.coerceAtLeast(MIN_SPEED), inPart / 2 / inSpeed.coerceAtLeast(MIN_SPEED)).toLong()
}

/** What a natural change needs now: the next song loaded ([prepare]), the fade begun ([start]), and when to look again. */
data class FadeStep(val prepare: Boolean, val start: Boolean, val nextMs: Long)

/**
 * The plan for a song [leftMs] of time from its end that fades over [fadeMs]: load the next song [PREPARE_LEAD_MS]
 * before the fade, start the fade once it is [ready], and let a song too near its end play into the next one gapless.
 */
fun fadeStep(leftMs: Long, fadeMs: Long, ready: Boolean): FadeStep = when {
    leftMs <= FADE_STEP_MS -> FadeStep(prepare = false, start = false, nextMs = LOOK_EVERY_MS)
    leftMs > fadeMs + PREPARE_LEAD_MS -> FadeStep(prepare = false, start = false, nextMs = (leftMs - fadeMs - PREPARE_LEAD_MS).coerceIn(FADE_STEP_MS, LOOK_EVERY_MS))
    leftMs > fadeMs -> FadeStep(prepare = true, start = false, nextMs = (leftMs - fadeMs).coerceIn(FADE_STEP_MS, LOOK_EVERY_MS))
    else -> FadeStep(prepare = true, start = ready, nextMs = FADE_STEP_MS)
}
