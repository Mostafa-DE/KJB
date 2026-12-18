package app.lyrify.ui

import androidx.compose.runtime.Immutable
import app.lyrify.data.LyricsStatus
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.group_has_lyrics
import app.lyrify.sharedui.group_no_lyrics
import app.lyrify.sharedui.group_to_check
import app.lyrify.sharedui.group_waiting
import app.lyrify.sharedui.status_ai_aligned
import app.lyrify.sharedui.status_ai_aligned_sentence
import app.lyrify.sharedui.status_ai_failed
import app.lyrify.sharedui.status_ai_failed_sentence
import app.lyrify.sharedui.status_ai_instrumental
import app.lyrify.sharedui.status_ai_instrumental_sentence
import app.lyrify.sharedui.status_ai_rejected
import app.lyrify.sharedui.status_ai_rejected_sentence
import app.lyrify.sharedui.status_ai_transcribed
import app.lyrify.sharedui.status_ai_transcribed_sentence
import app.lyrify.sharedui.status_duration_mismatch
import app.lyrify.sharedui.status_duration_mismatch_sentence
import app.lyrify.sharedui.status_error
import app.lyrify.sharedui.status_error_sentence
import app.lyrify.sharedui.status_existing_plain
import app.lyrify.sharedui.status_existing_plain_sentence
import app.lyrify.sharedui.status_existing_sentence
import app.lyrify.sharedui.status_instrumental
import app.lyrify.sharedui.status_instrumental_sentence
import app.lyrify.sharedui.status_needs_check
import app.lyrify.sharedui.status_needs_check_sentence
import app.lyrify.sharedui.status_not_found
import app.lyrify.sharedui.status_not_found_sentence
import app.lyrify.sharedui.status_not_found_sentence_ai_on
import app.lyrify.sharedui.status_plain_only
import app.lyrify.sharedui.status_plain_only_sentence
import app.lyrify.sharedui.status_plain_only_sentence_ai_off
import app.lyrify.sharedui.status_plain_only_sentence_no_ai
import app.lyrify.sharedui.status_removed
import app.lyrify.sharedui.status_removed_sentence
import app.lyrify.sharedui.status_synced
import app.lyrify.sharedui.status_synced_sentence
import app.lyrify.sharedui.status_unidentified
import app.lyrify.sharedui.status_unidentified_sentence
import app.lyrify.sharedui.status_writing
import app.lyrify.sharedui.status_writing_sentence
import org.jetbrains.compose.resources.StringResource

/** Whether plain lyrics picked on the check list get synced: the AI syncs them when it is on, a phone it does not run on never. */
enum class PlainTiming {
    AI_ON,
    AI_OFF,
    NO_AI,
    ;

    companion object {
        /** [supported]: the AI runs on this phone (its chip and Android version, as the AI tab says); [enabled]: AI lyrics are on. */
        fun of(supported: Boolean, enabled: Boolean): PlainTiming = when {
            !supported -> NO_AI
            enabled -> AI_ON
            else -> AI_OFF
        }
    }
}

/** The four groups of the status bar, the Library and the Now tiles, in the order they show. */
enum class SongGroup(val label: StringResource, val statuses: List<LyricsStatus>, val tone: Tone, val icon: Int) {
    HAS_LYRICS(
        Res.string.group_has_lyrics,
        listOf(LyricsStatus.SYNCED, LyricsStatus.EXISTING, LyricsStatus.EXISTING_PLAIN, LyricsStatus.AI_ALIGNED, LyricsStatus.AI_TRANSCRIBED),
        Tone.SYNCED,
        glyph(Glyph.LYRICS_FILL),
    ),
    TO_CHECK(Res.string.group_to_check, listOf(LyricsStatus.NEEDS_CHECK), Tone.CHECK, glyph(Glyph.HELP_FILL)),
    WAITING(
        Res.string.group_waiting,
        listOf(LyricsStatus.PLAIN_ONLY, LyricsStatus.ERROR, LyricsStatus.AI_FAILED, LyricsStatus.WRITING),
        Tone.PLAIN,
        glyph(Glyph.HOURGLASS_TOP_FILL),
    ),
    NO_LYRICS(
        Res.string.group_no_lyrics,
        listOf(
            LyricsStatus.NOT_FOUND,
            LyricsStatus.INSTRUMENTAL,
            LyricsStatus.AI_INSTRUMENTAL,
            LyricsStatus.AI_REJECTED,
            LyricsStatus.DURATION_MISMATCH,
            LyricsStatus.UNIDENTIFIED,
            LyricsStatus.REMOVED,
        ),
        Tone.NONE,
        glyph(Glyph.SEARCH_OFF),
    ),
}

val LyricsStatus.group: SongGroup get() = SongGroup.entries.first { this in it.statuses }

/**
 * How [status] reads everywhere: a short [label] on pills, badges and chips, an [icon] and a [tone]; its [sentence]
 * only in the song sheet. The same words wherever the status shows.
 */
@Immutable
data class StatusStyle(val status: LyricsStatus, val label: StringResource, val icon: Int, val tone: Tone) {
    val group: SongGroup get() = status.group

    /** The sheet's sentence; for plain lyrics and songs with none online it says what the AI does ([timing]). */
    fun sentence(timing: PlainTiming): StringResource = when (status) {
        LyricsStatus.SYNCED -> Res.string.status_synced_sentence
        LyricsStatus.EXISTING -> Res.string.status_existing_sentence
        LyricsStatus.EXISTING_PLAIN -> Res.string.status_existing_plain_sentence
        LyricsStatus.AI_ALIGNED -> Res.string.status_ai_aligned_sentence
        LyricsStatus.AI_TRANSCRIBED -> Res.string.status_ai_transcribed_sentence
        LyricsStatus.NEEDS_CHECK -> Res.string.status_needs_check_sentence
        LyricsStatus.PLAIN_ONLY -> when (timing) {
            PlainTiming.AI_ON -> Res.string.status_plain_only_sentence
            PlainTiming.AI_OFF -> Res.string.status_plain_only_sentence_ai_off
            PlainTiming.NO_AI -> Res.string.status_plain_only_sentence_no_ai
        }
        LyricsStatus.ERROR -> Res.string.status_error_sentence
        LyricsStatus.AI_FAILED -> Res.string.status_ai_failed_sentence
        LyricsStatus.WRITING -> Res.string.status_writing_sentence
        LyricsStatus.NOT_FOUND -> if (timing == PlainTiming.AI_ON) Res.string.status_not_found_sentence_ai_on else Res.string.status_not_found_sentence
        LyricsStatus.INSTRUMENTAL -> Res.string.status_instrumental_sentence
        LyricsStatus.AI_INSTRUMENTAL -> Res.string.status_ai_instrumental_sentence
        LyricsStatus.AI_REJECTED -> Res.string.status_ai_rejected_sentence
        LyricsStatus.DURATION_MISMATCH -> Res.string.status_duration_mismatch_sentence
        LyricsStatus.UNIDENTIFIED -> Res.string.status_unidentified_sentence
        LyricsStatus.REMOVED -> Res.string.status_removed_sentence
    }
}

/**
 * The spec's status set: one label, one icon and one tone per status. Only "To check", errors and the AI's work stand out.
 * A lyrics file that was already there reads by what it holds: Synced like KJB's own with timed lines, else Lyrics.
 */
val LyricsStatus.style: StatusStyle
    get() = when (this) {
        LyricsStatus.SYNCED -> StatusStyle(this, Res.string.status_synced, glyph(Glyph.LYRICS_FILL), Tone.SYNCED)
        LyricsStatus.EXISTING -> StatusStyle(this, Res.string.status_synced, glyph(Glyph.LYRICS_FILL), Tone.SYNCED)
        LyricsStatus.EXISTING_PLAIN -> StatusStyle(this, Res.string.status_existing_plain, glyph(Glyph.LYRICS), Tone.SYNCED)
        LyricsStatus.AI_ALIGNED -> StatusStyle(this, Res.string.status_ai_aligned, glyph(Glyph.AUTO_AWESOME_FILL), Tone.AI_SYNCED)
        LyricsStatus.AI_TRANSCRIBED -> StatusStyle(this, Res.string.status_ai_transcribed, glyph(Glyph.HEARING_FILL), Tone.AI_WRITTEN)
        LyricsStatus.NEEDS_CHECK -> StatusStyle(this, Res.string.status_needs_check, glyph(Glyph.HELP_FILL), Tone.CHECK)
        LyricsStatus.PLAIN_ONLY -> StatusStyle(this, Res.string.status_plain_only, glyph(Glyph.HOURGLASS_TOP_FILL), Tone.PLAIN)
        LyricsStatus.ERROR -> StatusStyle(this, Res.string.status_error, glyph(Glyph.SYNC_PROBLEM), Tone.ERROR)
        LyricsStatus.AI_FAILED -> StatusStyle(this, Res.string.status_ai_failed, glyph(Glyph.REPLAY), Tone.ERROR)
        LyricsStatus.WRITING -> StatusStyle(this, Res.string.status_writing, glyph(Glyph.SAVE), Tone.NONE)
        LyricsStatus.NOT_FOUND -> StatusStyle(this, Res.string.status_not_found, glyph(Glyph.SEARCH_OFF), Tone.NONE)
        LyricsStatus.INSTRUMENTAL -> StatusStyle(this, Res.string.status_instrumental, glyph(Glyph.PIANO), Tone.INSTRUMENTAL)
        LyricsStatus.AI_INSTRUMENTAL -> StatusStyle(this, Res.string.status_ai_instrumental, glyph(Glyph.VOICE_OVER_OFF), Tone.INSTRUMENTAL)
        LyricsStatus.AI_REJECTED -> StatusStyle(this, Res.string.status_ai_rejected, glyph(Glyph.DO_NOT_DISTURB_ON), Tone.NONE)
        LyricsStatus.DURATION_MISMATCH -> StatusStyle(this, Res.string.status_duration_mismatch, glyph(Glyph.DIFFERENCE), Tone.NONE)
        LyricsStatus.UNIDENTIFIED -> StatusStyle(this, Res.string.status_unidentified, glyph(Glyph.PERSON_OFF), Tone.NONE)
        LyricsStatus.REMOVED -> StatusStyle(this, Res.string.status_removed, glyph(Glyph.DELETE), Tone.NONE)
    }
