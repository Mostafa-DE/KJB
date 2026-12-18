package app.lyrify.ui

import app.lyrify.sharedui.R as UiR
import org.jetbrains.compose.resources.StringResource
import app.lyrify.data.LyricsStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class StatusStyleTest {
    private val sharedStrings: Map<*, *> = run {
        val resClass = Class.forName("app.lyrify.sharedui.Res")
        val resources = Class.forName("app.lyrify.sharedui.ActualResourceCollectorsKt")
            .getMethod("getAllStringResources", resClass)
            .invoke(null, resClass.getField("INSTANCE").get(null))
        check(resources is Map<*, *>)
        resources
    }

    /** :shared-ui's strings. Res is internal, so the names are read the way StringsParityTest reads them. */
    private fun sharedString(name: String): StringResource {
        val resource = sharedStrings[name]
        check(resource is StringResource) { name }
        return resource
    }

    /** One row of the spec's status set (section 4): group, tone, icon, label, sentence (AI on). */
    private data class Row(val status: LyricsStatus, val group: SongGroup, val tone: Tone, val icon: Int, val label: StringResource, val sentence: StringResource)

    private val table = listOf(
        Row(LyricsStatus.SYNCED, SongGroup.HAS_LYRICS, Tone.SYNCED, UiR.drawable.ic_lyrics_fill, sharedString("status_synced"), sharedString("status_synced_sentence")),
        Row(LyricsStatus.EXISTING, SongGroup.HAS_LYRICS, Tone.SYNCED, UiR.drawable.ic_lyrics_fill, sharedString("status_synced"), sharedString("status_existing_sentence")),
        Row(
            LyricsStatus.EXISTING_PLAIN, SongGroup.HAS_LYRICS, Tone.SYNCED, UiR.drawable.ic_lyrics,
            sharedString("status_existing_plain"), sharedString("status_existing_plain_sentence"),
        ),
        Row(LyricsStatus.AI_ALIGNED, SongGroup.HAS_LYRICS, Tone.AI_SYNCED, UiR.drawable.ic_auto_awesome_fill, sharedString("status_ai_aligned"), sharedString("status_ai_aligned_sentence")),
        Row(
            LyricsStatus.AI_TRANSCRIBED, SongGroup.HAS_LYRICS, Tone.AI_WRITTEN, UiR.drawable.ic_hearing_fill,
            sharedString("status_ai_transcribed"), sharedString("status_ai_transcribed_sentence"),
        ),
        Row(LyricsStatus.NEEDS_CHECK, SongGroup.TO_CHECK, Tone.CHECK, UiR.drawable.ic_help_fill, sharedString("status_needs_check"), sharedString("status_needs_check_sentence")),
        Row(LyricsStatus.PLAIN_ONLY, SongGroup.WAITING, Tone.PLAIN, UiR.drawable.ic_hourglass_top_fill, sharedString("status_plain_only"), sharedString("status_plain_only_sentence")),
        Row(LyricsStatus.ERROR, SongGroup.WAITING, Tone.ERROR, UiR.drawable.ic_sync_problem, sharedString("status_error"), sharedString("status_error_sentence")),
        Row(LyricsStatus.AI_FAILED, SongGroup.WAITING, Tone.ERROR, UiR.drawable.ic_replay, sharedString("status_ai_failed"), sharedString("status_ai_failed_sentence")),
        Row(LyricsStatus.WRITING, SongGroup.WAITING, Tone.NONE, UiR.drawable.ic_save, sharedString("status_writing"), sharedString("status_writing_sentence")),
        Row(LyricsStatus.NOT_FOUND, SongGroup.NO_LYRICS, Tone.NONE, UiR.drawable.ic_search_off, sharedString("status_not_found"), sharedString("status_not_found_sentence_ai_on")),
        Row(LyricsStatus.INSTRUMENTAL, SongGroup.NO_LYRICS, Tone.INSTRUMENTAL, UiR.drawable.ic_piano, sharedString("status_instrumental"), sharedString("status_instrumental_sentence")),
        Row(
            LyricsStatus.AI_INSTRUMENTAL, SongGroup.NO_LYRICS, Tone.INSTRUMENTAL, UiR.drawable.ic_voice_over_off,
            sharedString("status_ai_instrumental"), sharedString("status_ai_instrumental_sentence"),
        ),
        Row(LyricsStatus.AI_REJECTED, SongGroup.NO_LYRICS, Tone.NONE, UiR.drawable.ic_do_not_disturb_on, sharedString("status_ai_rejected"), sharedString("status_ai_rejected_sentence")),
        Row(
            LyricsStatus.DURATION_MISMATCH, SongGroup.NO_LYRICS, Tone.NONE, UiR.drawable.ic_difference,
            sharedString("status_duration_mismatch"), sharedString("status_duration_mismatch_sentence"),
        ),
        Row(LyricsStatus.UNIDENTIFIED, SongGroup.NO_LYRICS, Tone.NONE, UiR.drawable.ic_person_off, sharedString("status_unidentified"), sharedString("status_unidentified_sentence")),
        Row(LyricsStatus.REMOVED, SongGroup.NO_LYRICS, Tone.NONE, UiR.drawable.ic_delete, sharedString("status_removed"), sharedString("status_removed_sentence")),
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
        assertEquals(LyricsMark.SYNCED, lyricsMark(LyricsStatus.EXISTING))
        assertEquals(LyricsMark.PLAIN, lyricsMark(LyricsStatus.EXISTING_PLAIN))
    }

    @Test
    fun `plain lyrics say what becomes of them, AI on, off or not on this phone`() {
        val plain = LyricsStatus.PLAIN_ONLY.style
        assertEquals(sharedString("status_plain_only_sentence"), plain.sentence(PlainTiming.AI_ON))
        assertEquals(sharedString("status_plain_only_sentence_ai_off"), plain.sentence(PlainTiming.AI_OFF))
        assertEquals(sharedString("status_plain_only_sentence_no_ai"), plain.sentence(PlainTiming.NO_AI))
    }

    @Test
    fun `songs with no lyrics online mention the AI only while it is on`() {
        val notFound = LyricsStatus.NOT_FOUND.style
        assertEquals(sharedString("status_not_found_sentence_ai_on"), notFound.sentence(PlainTiming.AI_ON))
        assertEquals(sharedString("status_not_found_sentence"), notFound.sentence(PlainTiming.AI_OFF))
        assertEquals(sharedString("status_not_found_sentence"), notFound.sentence(PlainTiming.NO_AI))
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
            listOf(UiR.string.group_has_lyrics, UiR.string.group_to_check, UiR.string.group_waiting, UiR.string.group_no_lyrics),
            SongGroup.entries.map { it.label },
        )
        assertEquals(listOf(Tone.SYNCED, Tone.CHECK, Tone.PLAIN, Tone.NONE), SongGroup.entries.map { it.tone })
        assertEquals(
            listOf(UiR.drawable.ic_lyrics_fill, UiR.drawable.ic_help_fill, UiR.drawable.ic_hourglass_top_fill, UiR.drawable.ic_search_off),
            SongGroup.entries.map { it.icon },
        )
    }

}
