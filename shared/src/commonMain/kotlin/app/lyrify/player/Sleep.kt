@file:kotlin.jvm.JvmName("SleepShared")

package app.lyrify.player

/** The sleep sheet's choices: minutes after a time, songs after songs (1 is "End of song"). */
val SLEEP_MINUTES: List<Int> = listOf(15, 30, 45, 60)
val SLEEP_SONGS: List<Int> = listOf(1, 3, 5)

/** Custom choices, and the fade at the end (user feedback 2026-11-11: longer, from 10 s). */
val SLEEP_CUSTOM_MINUTES: IntRange = 1..180
val SLEEP_CUSTOM_SONGS: IntRange = 1..30
const val SLEEP_FADE_MS: Long = 15_000

/** How often the fade steps, and how often a last song of unknown length or end is looked at. */
private const val FADE_STEP_MS: Long = 100
private const val LOOK_EVERY_MS: Long = 1_000

/** A sleep timer that runs. [custom] when it came from Custom. */
sealed interface SleepTimer {
    val custom: Boolean

    /** Stops at [endsAt] (elapsed realtime, so the phone's clock changing does not move it), [minutes] after it was set. */
    data class ByTime(val endsAt: Long, val minutes: Int, override val custom: Boolean = false) : SleepTimer

    /** Stops at the end of the song [left] songs on, the one playing counting as the first; [songs] were chosen. */
    data class BySongs(val songs: Int, val left: Int, override val custom: Boolean = false) : SleepTimer

    /**
     * A book's "End of chapter" in a file of chapters: stops at [endMs] in the file, the end of the chapter playing; a
     * seek moves it to the end of the chapter it lands in ([seekedTo]), from the chapters' [ends].
     */
    data class ByChapter(val endMs: Long, val ends: List<Long>, override val custom: Boolean = false) : SleepTimer
}

/** "End of chapter" after a seek to [positionMs]: the end of the chapter it lands in. */
fun SleepTimer.ByChapter.seekedTo(positionMs: Long): SleepTimer.ByChapter = copy(endMs = ends.firstOrNull { it > positionMs } ?: ends.lastOrNull() ?: endMs)

/** A timer of [minutes], set at [now] (elapsed realtime). */
fun sleepFor(minutes: Int, now: Long, custom: Boolean = false): SleepTimer = SleepTimer.ByTime(now + minutes * 60_000L, minutes, custom)

/** A timer of [songs] songs, the one playing the first. */
fun sleepAfter(songs: Int, custom: Boolean = false): SleepTimer = SleepTimer.BySongs(songs, songs, custom)

/**
 * How long until the music stops, at [now] with the song at [positionMs] of [durationMs] playing at [speed]: by time,
 * until then; by songs, until the end of the last song once it plays; null while other songs come first or the song's
 * length is unknown.
 */
fun sleepLeftMs(timer: SleepTimer, now: Long, positionMs: Long, durationMs: Long, speed: Float): Long? = when (timer) {
    is SleepTimer.ByTime -> (timer.endsAt - now).coerceAtLeast(0)
    is SleepTimer.BySongs -> if (timer.left > 1 || durationMs <= 0) null else ((durationMs - positionMs).coerceAtLeast(0) / speed.coerceAtLeast(MIN_SPEED)).toLong()
    is SleepTimer.ByChapter -> ((timer.endMs - positionMs).coerceAtLeast(0) / speed.coerceAtLeast(MIN_SPEED)).toLong()
}

private const val MIN_SPEED: Float = 0.1f

/**
 * The fade's volume with [leftMs] to go: full until the last [SLEEP_FADE_MS], then down on an ease-out curve, the cube
 * of the share left, so it falls fast at first and slips gently into silence at the end, as the ear hears a smooth stop
 * (a straight line of the player's volume sounds loud until the last seconds, then drops).
 */
fun sleepFadeVolume(leftMs: Long): Float {
    val share = (leftMs.toFloat() / SLEEP_FADE_MS).coerceIn(0f, 1f)
    return share * share * share
}

/** What the timer does now: the player's [volume], whether the music [stops], and when to look again (null: once a song ends). */
data class SleepStep(val volume: Float, val stops: Boolean, val nextMs: Long?)

/**
 * The timer at [now], the song at [positionMs] of [durationMs] at [speed]. Paused inside the fade, the volume holds the
 * fade's level, so the music comes back on the curve, never at full; only the stop gives full volume back.
 */
fun sleepStep(timer: SleepTimer, now: Long, positionMs: Long, durationMs: Long, speed: Float): SleepStep {
    val left = sleepLeftMs(timer, now, positionMs, durationMs, speed)
    if ((timer is SleepTimer.ByTime || timer is SleepTimer.ByChapter) && left == 0L) return SleepStep(1f, stops = true, nextMs = null)
    val volume = if (left != null) sleepFadeVolume(left) else 1f
    val next = when {
        // Other songs first: nothing to do until one ends.
        timer is SleepTimer.BySongs && timer.left > 1 -> null
        left == null -> LOOK_EVERY_MS
        left <= SLEEP_FADE_MS -> FADE_STEP_MS
        // By time nothing moves the end; a song's end moves with seeks and pauses, so it is looked at again.
        timer is SleepTimer.ByTime -> left - SLEEP_FADE_MS
        else -> minOf(left - SLEEP_FADE_MS, LOOK_EVERY_MS)
    }
    return SleepStep(volume, stops = false, nextMs = next)
}

/** A song played to its end: by songs, one fewer to go, or null when that was the last (the music stops); by time, the same. */
fun sleepAfterSong(timer: SleepTimer): SleepTimer? = when (timer) {
    is SleepTimer.ByTime -> timer
    is SleepTimer.BySongs -> if (timer.left <= 1) null else timer.copy(left = timer.left - 1)
    // The file played to its end: past its last chapter.
    is SleepTimer.ByChapter -> null
}
