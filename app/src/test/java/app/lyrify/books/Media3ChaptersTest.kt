package app.lyrify.books

import androidx.media3.common.C
import androidx.media3.common.Label
import androidx.media3.common.Metadata
import androidx.media3.extractor.metadata.id3.ChapterFrame
import androidx.media3.extractor.metadata.id3.ChapterTocFrame
import androidx.media3.extractor.metadata.id3.Id3Frame
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import org.junit.Assert.assertEquals
import org.junit.Test
import androidx.media3.extractor.metadata.Chapter as Media3Chapter

/** The mapping of Media3's entries to a book's chapters ([chaptersOf]). Made-up names only. */
class Media3ChaptersTest {
    private fun frame(id: String, start: Int, end: Int, title: String?): ChapterFrame =
        ChapterFrame(id, start, end, C.INDEX_UNSET.toLong(), C.INDEX_UNSET.toLong(), title?.let { arrayOf<Id3Frame>(TextInformationFrame("TIT2", null, listOf(it))) } ?: emptyArray())

    @Test
    fun `MP4 chapters map as they are, an unknown end taken from the next start or the length`() {
        val entries = listOf<Metadata.Entry>(
            Media3Chapter.Builder().setStartTimeMs(0).setEndTimeMs(C.TIME_UNSET).setTitle(Label(null, "Chapter One")).build(),
            Media3Chapter.Builder().setStartTimeMs(4_000).setEndTimeMs(C.TIME_UNSET).setTitle(Label(null, "Chapter Two")).build(),
            Media3Chapter.Builder().setStartTimeMs(8_000).setEndTimeMs(C.TIME_UNSET).build(),
        )
        assertEquals(listOf(Chapter(0, 4_000, "Chapter One"), Chapter(4_000, 8_000, "Chapter Two"), Chapter(8_000, 12_000, null)), chaptersOf(entries, 12_000))
    }

    @Test
    fun `ID3 chapters come in time order, titled by their TIT2`() {
        val entries = listOf<Metadata.Entry>(
            frame("ch2", 8_000, 12_000, "Chapter Three"),
            frame("ch0", 0, 4_000, "Chapter One"),
            frame("ch1", 4_000, 8_000, null),
            ChapterTocFrame("toc", true, true, arrayOf("ch0", "ch1", "ch2"), emptyArray()),
            TextInformationFrame("TIT2", null, listOf("Lantern Keeper")),
        )
        assertEquals(listOf(Chapter(0, 4_000, "Chapter One"), Chapter(4_000, 8_000, null), Chapter(8_000, 12_000, "Chapter Three")), chaptersOf(entries, 12_000))
        // Without a CTOC: by start.
        assertEquals(listOf(0L, 4_000L, 8_000L), chaptersOf(entries.take(3), 12_000).map { it.startMs })
    }

    @Test
    fun `chapters come in time order inside the file, whatever order or times the table has`() {
        // A root CTOC that lists the chapters out of time order.
        val toc = listOf<Metadata.Entry>(
            frame("ch2", 8_000, 12_000, "Chapter Three"),
            frame("ch0", 0, 4_000, "Chapter One"),
            frame("ch1", 4_000, 8_000, "Chapter Two"),
            ChapterTocFrame("toc", true, true, arrayOf("ch2", "ch0", "ch1"), emptyArray()),
        )
        assertEquals(listOf(0L, 4_000L, 8_000L), chaptersOf(toc, 12_000).map { it.startMs })
        // MP4 chapters out of order, one past the end of the file, and an end past it (and past the next start).
        val mp4 = listOf<Metadata.Entry>(
            Media3Chapter.Builder().setStartTimeMs(8_000).setEndTimeMs(C.TIME_UNSET).build(),
            Media3Chapter.Builder().setStartTimeMs(0).setEndTimeMs(C.TIME_UNSET).build(),
            Media3Chapter.Builder().setStartTimeMs(20_000).setEndTimeMs(C.TIME_UNSET).build(),
            Media3Chapter.Builder().setStartTimeMs(4_000).setEndTimeMs(99_000).build(),
        )
        val read = chaptersOf(mp4, 12_000)
        assertEquals(listOf(Chapter(0, 4_000, null), Chapter(4_000, 8_000, null), Chapter(8_000, 12_000, null)), read)
        assertEquals(1, chapterAt(read, 5_000))
        // A length MediaStore does not know (0) keeps every chapter, in time order.
        assertEquals(listOf(0L, 4_000L, 8_000L, 20_000L), chaptersOf(mp4, 0).map { it.startMs })
    }

    @Test
    fun `hidden chapters are left out, and without Chapter entries the Ogg comments are read`() {
        val hidden = Media3Chapter.Builder().setStartTimeMs(1_000).setEndTimeMs(2_000).setHidden(true).build()
        assertEquals(emptyList<Chapter>(), chaptersOf(listOf(hidden), 5_000))
        val ogg = listOf<Metadata.Entry>(VorbisComment("CHAPTER001", "00:00:00.000"), VorbisComment("CHAPTER001NAME", "Chapter One"), VorbisComment("TITLE", "Lantern Keeper"))
        assertEquals(listOf(Chapter(0, 5_000, "Chapter One")), chaptersOf(ogg, 5_000))
        assertEquals(emptyList<Chapter>(), chaptersOf(listOf(VorbisComment("TITLE", "Quiet Orchard")), 5_000))
    }
}
