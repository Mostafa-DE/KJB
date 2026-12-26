package app.lyrify.books

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.Metadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.metadata.id3.ChapterFrame
import androidx.media3.extractor.metadata.id3.ChapterTocFrame
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import androidx.media3.inspector.MetadataRetriever
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import androidx.media3.extractor.metadata.Chapter as Media3Chapter

/**
 * The chapters Media3 found in a file, from its tracks' metadata [entries]: its `Chapter` entries (MP4, ID3 `CHAP` with
 * its `TIT2` title) by [chaptersInOrder], hidden ones left out, those that start together in the root `CTOC`'s order. Without
 * any, the Ogg comments ([oggChapters]).
 */
@OptIn(UnstableApi::class)
fun chaptersOf(entries: List<Metadata.Entry>, durationMs: Long): List<Chapter> {
    val marks = entries.filterIsInstance<Media3Chapter>().filterNot { it.isHidden }
    if (marks.isEmpty()) return oggChapters(entries.filterIsInstance<VorbisComment>().map { it.key to it.value }, durationMs)
    val toc = entries.filterIsInstance<ChapterTocFrame>().firstOrNull { it.isRoot }?.children?.withIndex()?.associate { (at, id) -> id to at }
    // An end Media3 does not know is C.TIME_UNSET, before any start.
    return chaptersInOrder(marks.sortedBy { (it as? ChapterFrame)?.chapterId?.let { id -> toc?.get(id) } ?: Int.MAX_VALUE }.map { Chapter(it.startTimeMs, it.endTimeMs, titleOf(it)) }, durationMs)
}

/** A chapter's title: Media3's, else an ID3 chapter's TIT2 sub-frame; null when blank. */
@OptIn(UnstableApi::class)
private fun titleOf(mark: Media3Chapter): String? {
    mark.title?.value?.trim()?.takeIf(String::isNotEmpty)?.let { return it }
    val frame = mark as? ChapterFrame ?: return null
    return (0 until frame.subFrameCount).map(frame::getSubFrame).filterIsInstance<TextInformationFrame>().firstOrNull { it.id == "TIT2" }?.values?.firstOrNull()?.trim()?.takeIf(String::isNotEmpty)
}

/**
 * [ChapterReader] on its own thread: an MP4's QuickTime chapter track ([quickTimeChapters]), else what Media3's
 * MetadataRetriever reads (an MP4's Nero chpl, ID3 CHAP, Ogg comments). An m4b with both has its QuickTime chapters,
 * even when its chpl says otherwise: they are the ones Apple's players show and its tools write, with no 255-byte titles,
 * and a chpl is most often a copy written beside them. In the longer of the file's own length and MediaStore's
 * ([QuickTimeRead.lengthMs]).
 */
@OptIn(UnstableApi::class)
class Media3Chapters(private val context: Context, private val log: (String) -> Unit = {}) : ChapterReader {
    override suspend fun read(path: String, durationMs: Long): ReadChapters? = withContext(Dispatchers.IO) {
        try {
            val mp4 = quickTimeChapters(File(path))
            ReadChapters(if (mp4.chapters.isEmpty()) media3Chapters(path, durationMs) else chaptersInOrder(mp4.chapters, mp4.lengthMs(durationMs)), mp4.leftOut)
        } catch (e: ExecutionException) {
            log("books: chapters not read (${(e.cause ?: e).javaClass.simpleName})")
            null
        } catch (e: TimeoutException) {
            log("books: chapters not read (${e.javaClass.simpleName})")
            null
        } catch (e: IOException) {
            log("books: chapters not read (${e.javaClass.simpleName})")
            null
        }
    }

    /** The chapters in every track's metadata entries ([chaptersOf]) as Media3's MetadataRetriever reads them, in the longer of the length it reads and [durationMs]. */
    private fun media3Chapters(path: String, durationMs: Long): List<Chapter> =
        MetadataRetriever.Builder(context, MediaItem.fromUri(Uri.fromFile(File(path)))).build().use { retriever ->
            val groups = retriever.retrieveTrackGroups().get(READ_WAIT_S, TimeUnit.SECONDS)
            val entries = (0 until groups.length).flatMap { g ->
                val group = groups[g]
                (0 until group.length).flatMap { f -> group.getFormat(f).metadata?.let { metadata -> (0 until metadata.length()).map(metadata::get) }.orEmpty() }
            }
            chaptersOf(entries, (retriever.retrieveDurationUs().get(READ_WAIT_S, TimeUnit.SECONDS) / 1_000).coerceAtLeast(durationMs))
        }

    private companion object {
        /** A file of hundreds of chapters is read in well under this. */
        const val READ_WAIT_S: Long = 30
    }
}
