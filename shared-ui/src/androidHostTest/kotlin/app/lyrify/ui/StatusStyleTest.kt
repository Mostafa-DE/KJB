package app.lyrify.ui

import app.lyrify.data.LyricsStatus
import app.lyrify.sharedui.R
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
import org.junit.Assert.assertEquals
import org.junit.Test

class StatusStyleTest {
    /** One row of the spec's status set (section 4): group, tone, icon, label, sentence (AI on). */
    private data class Row(val status: LyricsStatus, val group: SongGroup, val tone: Tone, val icon: Int, val label: StringResource, val sentence: StringResource)

    private val table = listOf(
        Row(LyricsStatus.SYNCED, SongGroup.HAS_LYRICS, Tone.SYNCED, R.drawable.ic_lyrics_fill, Res.string.status_synced, Res.string.status_synced_sentence),
        Row(LyricsStatus.EXISTING, SongGroup.HAS_LYRICS, Tone.SYNCED, R.drawable.ic_lyrics_fill, Res.string.status_synced, Res.string.status_existing_sentence),
        Row(
            LyricsStatus.EXISTING_PLAIN, SongGroup.HAS_LYRICS, Tone.SYNCED, R.drawable.ic_lyrics,
            Res.string.status_existing_plain, Res.string.status_existing_plain_sentence,
        ),
        Row(LyricsStatus.AI_ALIGNED, SongGroup.HAS_LYRICS, Tone.AI_SYNCED, R.drawable.ic_auto_awesome_fill, Res.string.status_ai_aligned, Res.string.status_ai_aligned_sentence),
        Row(
            LyricsStatus.AI_TRANSCRIBED, SongGroup.HAS_LYRICS, Tone.AI_WRITTEN, R.drawable.ic_hearing_fill,
            Res.string.status_ai_transcribed, Res.string.status_ai_transcribed_sentence,
        ),
        Row(LyricsStatus.NEEDS_CHECK, SongGroup.TO_CHECK, Tone.CHECK, R.drawable.ic_help_fill, Res.string.status_needs_check, Res.string.status_needs_check_sentence),
        Row(LyricsStatus.PLAIN_ONLY, SongGroup.WAITING, Tone.PLAIN, R.drawable.ic_hourglass_top_fill, Res.string.status_plain_only, Res.string.status_plain_only_sentence),
        Row(LyricsStatus.ERROR, SongGroup.WAITING, Tone.ERROR, R.drawable.ic_sync_problem, Res.string.status_error, Res.string.status_error_sentence),
        Row(LyricsStatus.AI_FAILED, SongGroup.WAITING, Tone.ERROR, R.drawable.ic_replay, Res.string.status_ai_failed, Res.string.status_ai_failed_sentence),
        Row(LyricsStatus.WRITING, SongGroup.WAITING, Tone.NONE, R.drawable.ic_save, Res.string.status_writing, Res.string.status_writing_sentence),
        Row(LyricsStatus.NOT_FOUND, SongGroup.NO_LYRICS, Tone.NONE, R.drawable.ic_search_off, Res.string.status_not_found, Res.string.status_not_found_sentence_ai_on),
        Row(LyricsStatus.INSTRUMENTAL, SongGroup.NO_LYRICS, Tone.INSTRUMENTAL, R.drawable.ic_piano, Res.string.status_instrumental, Res.string.status_instrumental_sentence),
        Row(
            LyricsStatus.AI_INSTRUMENTAL, SongGroup.NO_LYRICS, Tone.INSTRUMENTAL, R.drawable.ic_voice_over_off,
            Res.string.status_ai_instrumental, Res.string.status_ai_instrumental_sentence,
        ),
        Row(LyricsStatus.AI_REJECTED, SongGroup.NO_LYRICS, Tone.NONE, R.drawable.ic_do_not_disturb_on, Res.string.status_ai_rejected, Res.string.status_ai_rejected_sentence),
        Row(
            LyricsStatus.DURATION_MISMATCH, SongGroup.NO_LYRICS, Tone.NONE, R.drawable.ic_difference,
            Res.string.status_duration_mismatch, Res.string.status_duration_mismatch_sentence,
        ),
        Row(LyricsStatus.UNIDENTIFIED, SongGroup.NO_LYRICS, Tone.NONE, R.drawable.ic_person_off, Res.string.status_unidentified, Res.string.status_unidentified_sentence),
        Row(LyricsStatus.REMOVED, SongGroup.NO_LYRICS, Tone.NONE, R.drawable.ic_delete, Res.string.status_removed, Res.string.status_removed_sentence),
    )

    @Test
    fun `the table covers all 17 statuses once`() {
        assertEquals(17, LyricsStatus.entries.size)
        assertEquals(17, table.size)
        assertEquals(LyricsStatus.entries.toSet(), table.map { it.status }.toSet())
    }

    @Test
    fun `each status has its group, tone, icon, label and sentence`() {
        table.forEach { row ->
            val style = row.status.style
            assertEquals(row.status.name, row.group, row.status.group)
            assertEquals(row.status.name, row.group, style.group)
            assertEquals(row.status.name, row.tone, style.tone)
            assertEquals(row.status.name, row.icon, style.icon)
            assertEquals(row.status.name, row.label, style.label)
            assertEquals(row.status.name, row.sentence, style.sentence(PlainTiming.AI_ON))
        }
    }

    @Test
    fun `one label per status, except a lyrics file already there, which reads by what it holds`() {
        // The phone: a synced .lrc copied next to a song read "Had lyrics" where synced songs read "Synced".
        assertEquals(LyricsStatus.SYNCED.style.label, LyricsStatus.EXISTING.style.label)
        assertEquals(16, LyricsStatus.entries.map { it.style.label }.toSet().size)
    }

    @Test
    fun `plain lyrics say what becomes of them, AI on, off or not on this phone`() {
        val plain = LyricsStatus.PLAIN_ONLY.style
        assertEquals(Res.string.status_plain_only_sentence, plain.sentence(PlainTiming.AI_ON))
        assertEquals(Res.string.status_plain_only_sentence_ai_off, plain.sentence(PlainTiming.AI_OFF))
        assertEquals(Res.string.status_plain_only_sentence_no_ai, plain.sentence(PlainTiming.NO_AI))
    }

    @Test
    fun `songs with no lyrics online mention the AI only while it is on`() {
        val notFound = LyricsStatus.NOT_FOUND.style
        assertEquals(Res.string.status_not_found_sentence_ai_on, notFound.sentence(PlainTiming.AI_ON))
        assertEquals(Res.string.status_not_found_sentence, notFound.sentence(PlainTiming.AI_OFF))
        assertEquals(Res.string.status_not_found_sentence, notFound.sentence(PlainTiming.NO_AI))
    }

    @Test
    fun `other statuses read the same whatever the AI does`() {
        LyricsStatus.entries.filter { it != LyricsStatus.PLAIN_ONLY && it != LyricsStatus.NOT_FOUND }.forEach { status ->
            assertEquals(status.name, 1, PlainTiming.entries.map { status.style.sentence(it) }.toSet().size)
        }
    }

    @Test
    fun `groups hold their statuses in the spec's order, each status in one group`() {
        assertEquals(
            listOf(LyricsStatus.SYNCED, LyricsStatus.EXISTING, LyricsStatus.EXISTING_PLAIN, LyricsStatus.AI_ALIGNED, LyricsStatus.AI_TRANSCRIBED),
            SongGroup.HAS_LYRICS.statuses,
        )
        assertEquals(listOf(LyricsStatus.NEEDS_CHECK), SongGroup.TO_CHECK.statuses)
        assertEquals(listOf(LyricsStatus.PLAIN_ONLY, LyricsStatus.ERROR, LyricsStatus.AI_FAILED, LyricsStatus.WRITING), SongGroup.WAITING.statuses)
        assertEquals(
            listOf(
                LyricsStatus.NOT_FOUND, LyricsStatus.INSTRUMENTAL, LyricsStatus.AI_INSTRUMENTAL, LyricsStatus.AI_REJECTED,
                LyricsStatus.DURATION_MISMATCH, LyricsStatus.UNIDENTIFIED, LyricsStatus.REMOVED,
            ),
            SongGroup.NO_LYRICS.statuses,
        )
        assertEquals(LyricsStatus.entries.sorted(), SongGroup.entries.flatMap { it.statuses }.sorted())
    }

    @Test
    fun `groups have their label, tone and icon`() {
        assertEquals(
            listOf(Res.string.group_has_lyrics, Res.string.group_to_check, Res.string.group_waiting, Res.string.group_no_lyrics),
            SongGroup.entries.map { it.label },
        )
        assertEquals(listOf(Tone.SYNCED, Tone.CHECK, Tone.PLAIN, Tone.NONE), SongGroup.entries.map { it.tone })
        assertEquals(
            listOf(R.drawable.ic_lyrics_fill, R.drawable.ic_help_fill, R.drawable.ic_hourglass_top_fill, R.drawable.ic_search_off),
            SongGroup.entries.map { it.icon },
        )
    }
}
