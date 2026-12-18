package app.lyrify.books

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Label
import androidx.media3.common.MediaItem
import androidx.media3.common.Metadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.metadata.id3.ChapterFrame
import androidx.media3.extractor.metadata.id3.ChapterTocFrame
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import androidx.media3.inspector.MetadataRetriever
import app.lyrify.library.Library
import app.lyrify.library.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.Charset
import java.nio.channels.SeekableByteChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import androidx.media3.extractor.metadata.Chapter as Media3Chapter

// A book's chapters (research section 1): MP4 QuickTime chapter tracks are KJB's own reader here ([quickTimeChapters]),
// as Media3's MetadataRetriever leaves them out; it reads the rest, MP4's Nero chpl and ID3 CHAP frames ordered by CTOC;
// Ogg Vorbis and Opus CHAPTERxxx comments are KJB's own parser here; a folder book's chapters are its files
// ([partChapters]). A book without marks has none: no made-up parts.

/**
 * Ogg Vorbis and Opus chapters from the file's comments ([comments], key and value as written): `CHAPTER001` is a start
 * as `HH:MM:SS.mmm` and `CHAPTER001NAME` its title. The number only orders them, from 000 (ffmpeg) or 001 (the Vorbis
 * convention); a chapter whose time cannot be read, or that starts past the end of the file, is left out, the rest kept.
 * Each ends where the next starts, the last at [durationMs] (0 when unknown: then nothing is left out by time). Every
 * one: the book keeps [BookState.MAX_CHAPTERS] and counts the rest ([BookState.withChapters]).
 */
fun oggChapters(comments: List<Pair<String, String>>, durationMs: Long): List<Chapter> {
    val starts = HashMap<Int, Long>()
    val names = HashMap<Int, String>()
    comments.forEach { (key, value) ->
        val match = OGG_CHAPTER.matchEntire(key.trim()) ?: return@forEach
        val number = match.groupValues[1].toIntOrNull() ?: return@forEach
        if (match.groupValues[2].isEmpty()) chapterTime(value)?.let { starts[number] = it } else names[number] = value
    }
    val ordered = starts.entries.sortedWith(compareBy<Map.Entry<Int, Long>> { it.value }.thenBy { it.key }).filter { inFile(it.value, durationMs) }
    return ordered.mapIndexed { at, (number, start) ->
        val end = ordered.getOrNull(at + 1)?.value ?: durationMs
        Chapter(start, endIn(end, start, durationMs), names[number]?.trim()?.takeIf(String::isNotEmpty))
    }
}

/** Whether a chapter starting at [startMs] is in a file [durationMs] long (0: not known, so it is). */
private fun inFile(startMs: Long, durationMs: Long): Boolean = durationMs <= 0 || startMs < durationMs

/** A chapter's [endMs] within the file and never before its [startMs]. */
private fun endIn(endMs: Long, startMs: Long, durationMs: Long): Long = (if (durationMs > 0) endMs.coerceAtMost(durationMs) else endMs).coerceAtLeast(startMs)

/** `CHAPTER` and its number, then `NAME` or nothing, in any case. */
private val OGG_CHAPTER = Regex("""CHAPTER(\d{1,6})(NAME)?""", RegexOption.IGNORE_CASE)

/** A chapter time as Vorbis comments write it: `HH:MM:SS.mmm` (hours of any length, the fraction optional); null when it is not one. */
fun chapterTime(text: String): Long? {
    val match = CHAPTER_TIME.matchEntire(text.trim()) ?: return null
    val (hours, minutes, seconds, fraction) = match.destructured
    val minute = minutes.toInt()
    val second = seconds.toInt()
    if (minute >= 60 || second >= 60) return null
    val ms = fraction.take(3).padEnd(3, '0').ifEmpty { "000" }.toLong()
    return ((hours.toLong() * 60 + minute) * 60 + second) * 1_000 + ms
}

/** `H:MM:SS` with an optional `.fraction`. */
private val CHAPTER_TIME = Regex("""(\d{1,4}):(\d{2}):(\d{2})(?:\.(\d{1,9}))?""")

/**
 * The chapters Media3 found in a file, from its tracks' metadata [entries]: its `Chapter` entries (MP4, ID3 `CHAP` with
 * its `TIT2` title) in time order (the root `CTOC`'s order only between equal starts, as [chapterAt] searches by start);
 * hidden ones and those starting past the end of the file left out. Without any, the Ogg comments ([oggChapters]). Each
 * ends at the earlier of its own end and the next later chapter's start, the last without one at [durationMs]; every
 * end is within the file.
 */
@OptIn(UnstableApi::class)
fun chaptersOf(entries: List<Metadata.Entry>, durationMs: Long): List<Chapter> {
    val marks = entries.filterIsInstance<Media3Chapter>().filterNot { it.isHidden }
    if (marks.isEmpty()) return oggChapters(entries.filterIsInstance<VorbisComment>().map { it.key to it.value }, durationMs)
    val toc = entries.filterIsInstance<ChapterTocFrame>().firstOrNull { it.isRoot }?.children?.withIndex()?.associate { (at, id) -> id to at }
    val ordered = marks.sortedWith(compareBy<Media3Chapter> { it.startTimeMs.coerceAtLeast(0) }.thenBy { (it as? ChapterFrame)?.chapterId?.let { id -> toc?.get(id) } ?: Int.MAX_VALUE })
        .filter { inFile(it.startTimeMs, durationMs) }
        .distinctBy { it.startTimeMs.coerceAtLeast(0) to titleOf(it) }
    val starts = ordered.map { it.startTimeMs.coerceAtLeast(0) }.distinct()
    return ordered.map { mark ->
        val start = mark.startTimeMs.coerceAtLeast(0)
        val next = starts.getOrNull(starts.binarySearch(start) + 1)
        val end = listOfNotNull(mark.endTimeMs.takeIf { it != C.TIME_UNSET && it > start }, next).minOrNull() ?: durationMs
        Chapter(start, endIn(end, start, durationMs), titleOf(mark))
    }
}

/** A chapter's title: Media3's, else an ID3 chapter's TIT2 sub-frame; null when blank. */
@OptIn(UnstableApi::class)
private fun titleOf(mark: Media3Chapter): String? {
    mark.title?.value?.trim()?.takeIf(String::isNotEmpty)?.let { return it }
    val frame = mark as? ChapterFrame ?: return null
    return (0 until frame.subFrameCount).map(frame::getSubFrame).filterIsInstance<TextInformationFrame>().firstOrNull { it.id == "TIT2" }?.values?.firstOrNull()?.trim()?.takeIf(String::isNotEmpty)
}

/**
 * The chapters of an MP4's QuickTime chapter track, the shape most m4b books have (LibriVox's among them): the text track a
 * `moov/trak/tref/chap` box names, the audio track's first, one chapter a sample, starting at its `stts` time in that
 * track's own `mdhd` timescale and lasting its duration; the sample's place from `stsz` or `stz2`, `stsc` and `stco` or
 * `co64`; its text a 16-bit length, then UTF-8 or UTF-16, or a legacy 8-bit code page ([chapterText]). As Media3 chapters, so [chaptersOf]
 * orders them as any other. Media3's MetadataRetriever never gives these: it reads an MP4 without sample
 * tables, and Media3 reads a chapter track only with every track's table built (a 6 h book's half million audio samples)
 * and its text as UTF-8 only. Empty for a file that is no MP4 or has no such track. Bounded for any file: at most
 * [BookState.MAX_CHAPTERS] samples and [Mp4Boxes.MAX_BOXES] box headers, every table read only as far as its box and
 * those samples, nothing past the file's end. The [file] is only read: a channel opened for reading.
 */
@OptIn(UnstableApi::class)
fun quickTimeChapters(file: SeekableByteChannel): QuickTimeRead {
    val boxes = Mp4Boxes(file)
    val moov = boxes.children(0, file.size()).firstOrNull { it.type == MOOV } ?: return QuickTimeRead(emptyList(), 0, null)
    val top = boxes.children(moov)
    val tracks = top.filter { it.type == TRAK }.map { trak ->
        val inside = boxes.children(trak)
        val chapters = inside.firstOrNull { it.type == TREF }?.let(boxes::children)?.firstOrNull { it.type == CHAP }?.let(boxes::trackIds).orEmpty()
        val media = inside.firstOrNull { it.type == MDIA }
        Mp4Track(inside.firstOrNull { it.type == TKHD }?.let(boxes::trackId), chapters, media, sound = media?.let { boxes.handler(boxes.children(it)) } == SOUN)
    }
    // The audio track's references first: they name the book's chapters. Another track's chap box (a subtitle track's,
    // naming itself, say) is tried only after them, as Media3 takes one from any track.
    val chapterTrack = tracks.sortedByDescending { it.sound }.flatMap { it.chapters }.distinct().asSequence()
        .mapNotNull { id -> tracks.firstOrNull { it.id == id }?.media }
        .map { media -> media to boxes.chapterTrack(media) }
        .firstOrNull { (_, chapters) -> chapters.isNotEmpty() }
    return QuickTimeRead(chapterTrack?.second.orEmpty(), chapterTrack?.first?.let(boxes::sampleCount) ?: 0, top.firstOrNull { it.type == MVHD }?.let(boxes::lengthMs))
}

/** What [quickTimeChapters] reads in an MP4: its chapter track's first [chapters], the samples that track holds in all ([count]), and the movie's length ([durationMs], null when its `mvhd` says none). */
@OptIn(UnstableApi::class)
class QuickTimeRead(val chapters: List<Media3Chapter>, val count: Long, val durationMs: Long?)

/** A track as [quickTimeChapters] needs it: its id, the ids its `tref/chap` names, its `mdia` box, and whether it is [sound]. */
private class Mp4Track(val id: Long?, val chapters: List<Long>, val media: Mp4Box?, val sound: Boolean)

/** A box's [type] and its body, from [start] to [end] in the file. */
private class Mp4Box(val type: Int, val start: Long, val end: Long) {
    val size: Long get() = end - start
}

/** [quickTimeChapters]'s reads: box headers inside their parent and the file, at most [MAX_BOXES] of them; tables capped. */
@OptIn(UnstableApi::class)
private class Mp4Boxes(private val file: SeekableByteChannel) {
    private val length = file.size()
    private var headersLeft = MAX_BOXES

    /** The boxes in [start] to [end], in order, until one that does not fit there (a broken or cut file) or the cap. */
    fun children(start: Long, end: Long): List<Mp4Box> {
        val found = ArrayList<Mp4Box>()
        var at = start
        while (end - at >= 8 && headersLeft-- > 0) {
            val head = bytes(at, minOf(16L, end - at).toInt()) ?: break
            val type = head.int(4)
            val (header, size) = when (val small = head.u32(0)) {
                0L -> 8 to end - at
                1L -> if (head.size < 16) break else 16 to head.long(8)
                else -> 8 to small
            }
            if (size < header || size > end - at) break
            found += Mp4Box(type, at + header, at + size)
            at += size
        }
        return found
    }

    fun children(box: Mp4Box): List<Mp4Box> = children(box.start, box.end)

    /** A `tkhd`'s track id, after the creation and change times of its version. */
    fun trackId(tkhd: Mp4Box): Long? = body(tkhd, 0, 1)?.let { version -> body(tkhd, if (version[0].toInt() == 1) 20 else 12, 4)?.u32(0) }

    /** An `mvhd`'s length in ms, after the creation and change times of its version; null when it says none (0, or all ones). */
    fun lengthMs(mvhd: Mp4Box): Long? {
        val wide = body(mvhd, 0, 1)?.get(0)?.toInt() == 1
        val scale = body(mvhd, if (wide) 20 else 12, 4)?.u32(0)?.takeIf { it > 0 } ?: return null
        val ticks = (if (wide) body(mvhd, 24, 8)?.long(0) else body(mvhd, 16, 4)?.u32(0)?.takeIf { it != 0xFFFF_FFFFL }) ?: return null
        return ticks.takeIf { it in 1..Long.MAX_VALUE / 1_000 }?.let { it * 1_000 / scale }
    }

    /** The track ids a `chap` box names, at most [MAX_REFERENCES]. */
    fun trackIds(chap: Mp4Box): List<Long> {
        val count = minOf(chap.size / 4, MAX_REFERENCES.toLong()).toInt()
        val ids = body(chap, 0, count * 4) ?: return emptyList()
        return List(count) { ids.u32(it * 4) }
    }

    /** The handler of the track whose `mdia` holds the boxes [inside] (`soun`, `text`, `vide`...); null without one. */
    fun handler(inside: List<Mp4Box>): Int? = inside.firstOrNull { it.type == HDLR }?.let { body(it, 8, 4) }?.int(0)

    /** The chapters of the track whose `mdia` is [media]: none unless it is a text track with every table it needs. */
    fun chapterTrack(media: Mp4Box): List<Media3Chapter> {
        val inside = children(media)
        if (handler(inside) !in TEXT_HANDLERS) return emptyList()
        val timescale = inside.firstOrNull { it.type == MDHD }?.let(::timescale)?.takeIf { it > 0 } ?: return emptyList()
        val tables = inside.firstOrNull { it.type == MINF }?.let(::children)?.firstOrNull { it.type == STBL }?.let(::children) ?: return emptyList()
        fun table(type: Int) = tables.firstOrNull { it.type == type }
        val times = table(STTS)?.let(::times) ?: return emptyList()
        val sizes = table(STSZ)?.let(::sizes) ?: table(STZ2)?.let(::compactSizes) ?: return emptyList()
        val runs = table(STSC)?.let { entries(it, 0, 12) } ?: return emptyList()
        val chunks = table(STCO)?.let { offsets(it, 4) } ?: table(CO64)?.let { offsets(it, 8) } ?: return emptyList()
        val places = places(runs, chunks, sizes, minOf(times.size, sizes.size))
        return places.indices.mapNotNull { at ->
            val text = text(places[at], sizes[at]) ?: return@mapNotNull null
            val (start, duration) = times[at]
            // At most MAX_CHAPTERS samples of at most 2^32 ticks each: in milliseconds, far inside a Long.
            Media3Chapter.Builder()
                .setStartTimeMs(start * 1_000 / timescale)
                .setEndTimeMs((start + duration) * 1_000 / timescale)
                .setTitle(text.takeIf(String::isNotEmpty)?.let { Label(null, it) })
                .build()
        }
    }

    /** How many samples the track whose `mdia` is [media] holds, as its `stsz` or `stz2` says; 0 without either. */
    fun sampleCount(media: Mp4Box): Long {
        val tables = children(media).firstOrNull { it.type == MINF }?.let(::children)?.firstOrNull { it.type == STBL }?.let(::children) ?: return 0
        return tables.firstOrNull { it.type == STSZ || it.type == STZ2 }?.let { body(it, 8, 4) }?.u32(0) ?: 0
    }

    /** An `mdhd`'s timescale, after the creation and change times of its version. */
    private fun timescale(mdhd: Mp4Box): Long? = body(mdhd, 0, 1)?.let { version -> body(mdhd, if (version[0].toInt() == 1) 20 else 12, 4)?.u32(0) }

    /** Each sample's start and duration in ticks, from `stts`'s runs of equal durations, at most [BookState.MAX_CHAPTERS]. */
    private fun times(stts: Mp4Box): List<Pair<Long, Long>> {
        val runs = entries(stts, 0, 8) ?: return emptyList()
        val times = ArrayList<Pair<Long, Long>>()
        var start = 0L
        for (run in runs.indices step 2) {
            val duration = runs[run + 1]
            repeat(minOf(runs[run], (BookState.MAX_CHAPTERS - times.size).toLong()).toInt()) {
                times += start to duration
                start += duration
            }
        }
        return times
    }

    /** `stsz`: one size for every sample, or each sample's; at most [BookState.MAX_CHAPTERS]. */
    private fun sizes(stsz: Mp4Box): LongArray? {
        val fixed = body(stsz, 4, 8) ?: return null
        val same = fixed.u32(0)
        if (same != 0L) return LongArray(minOf(fixed.u32(4), BookState.MAX_CHAPTERS.toLong()).toInt()) { same }
        return entries(stsz, 4, 4)
    }

    /** `stz2`: each sample's size in 4, 8 or 16 bits (4-bit ones two to a byte, the first in the high half). */
    private fun compactSizes(stz2: Mp4Box): LongArray? {
        val head = body(stz2, 4, 8) ?: return null
        val bits = head[3].toInt()
        if (bits != 4 && bits != 8 && bits != 16) return null
        val count = minOf(head.u32(4), (stz2.size - 12) * 8 / bits, BookState.MAX_CHAPTERS.toLong()).toInt()
        val packed = body(stz2, 12, (count * bits + 7) / 8) ?: return null
        return LongArray(count) { at ->
            when (bits) {
                16 -> packed.u16(at * 2).toLong()
                8 -> packed[at].toLong() and 0xFF
                else -> (packed[at / 2].toInt() shr (if (at % 2 == 0) 4 else 0) and 0xF).toLong()
            }
        }
    }

    /** `stco` or `co64`: each chunk's place in the file, [width] bytes each. */
    private fun offsets(box: Mp4Box, width: Int): LongArray? {
        val table = entries(box, 0, width) ?: return null
        return if (width == 4) table else LongArray(table.size / 2) { table[it * 2] shl 32 or table[it * 2 + 1] }
    }

    /**
     * A full box's table, its count after the version, flags and [skip] more bytes: each entry's 32-bit fields in a row
     * ([width] bytes an entry), only as many entries as the count says, the box holds and [BookState.MAX_CHAPTERS].
     */
    private fun entries(box: Mp4Box, skip: Int, width: Int): LongArray? {
        val count = body(box, 4 + skip, 4)?.u32(0) ?: return null
        val entries = minOf(count, (box.size - 8 - skip) / width, BookState.MAX_CHAPTERS.toLong()).toInt()
        val table = body(box, 8 + skip, entries * width) ?: return null
        return LongArray(table.size / 4) { table.u32(it * 4) }
    }

    /**
     * Where each of the first [count] samples starts: chunk after chunk, the `stsc` [runs] (first chunk, samples in each,
     * description) saying how many samples each holds, one after another inside it. Fewer when the chunks run out.
     */
    private fun places(runs: LongArray, chunks: LongArray, sizes: LongArray, count: Int): LongArray {
        val places = LongArray(count)
        var sample = 0
        var run = -1
        for (chunk in chunks.indices) {
            while (run + 1 < runs.size / 3 && runs[(run + 1) * 3] <= chunk + 1L) run++
            var left = if (run >= 0) runs[run * 3 + 1] else 0L
            var at = chunks[chunk]
            while (left-- > 0 && sample < count) {
                places[sample] = at
                at += sizes[sample++]
            }
            if (sample == count) break
        }
        return places.copyOf(sample)
    }

    /** The text of the sample of [size] bytes at [offset], "" when it has none; null when the sample is not inside the file. */
    private fun text(offset: Long, size: Long): String? {
        if (size < 2 || offset < 0 || offset > length - size) return null
        val sample = bytes(offset, minOf(size, 2L + MAX_TEXT_BYTES).toInt()) ?: return null
        return chapterText(sample.copyOfRange(2, 2 + minOf(sample.u16(0), sample.size - 2)), cut = sample.u16(0) > MAX_TEXT_BYTES && sample.size == 2 + MAX_TEXT_BYTES)
    }

    /** [count] bytes from [offset] into [box]'s body; null when they are not all inside it. */
    private fun body(box: Mp4Box, offset: Int, count: Int): ByteArray? = if (count < 0 || offset + count > box.size) null else bytes(box.start + offset, count)

    /**
     * [count] bytes of the file from [at]; null when they are not all inside it (or it was cut short meanwhile), or a read
     * gives none: a channel may give 0 bytes, and one that kept doing so would be asked forever.
     */
    private fun bytes(at: Long, count: Int): ByteArray? {
        if (at < 0 || count < 0 || at > length - count) return null
        val read = ByteBuffer.allocate(count)
        file.position(at)
        while (read.hasRemaining()) if (file.read(read) <= 0) return null
        return read.array()
    }

    companion object {
        /** Box headers read in one file: a book has a few dozen. */
        const val MAX_BOXES: Int = 1_024

        /** Tracks one `chap` box may name: a text track, and pictures. */
        const val MAX_REFERENCES: Int = 16

        /** A title's bytes read, past [BookState.MAX_TITLE] characters in any encoding. */
        const val MAX_TEXT_BYTES: Int = 1_024
    }
}

/**
 * A chapter sample's text, up to a NUL, its line breaks one space, trimmed: UTF-16 after its byte order mark; else UTF-8
 * (its own mark dropped), or UTF-16 without a mark when that UTF-8 has a control other than a tab or line break, or a
 * NUL before the end, and a byte order reads every byte up to the last that is not NUL (4 or more) as Latin-1 other
 * than controls and, past it, letters, digits, marks, spaces and punctuation of one block of 256 (one script), marks
 * aside; of two such orders, the one with more Latin-1. Bytes that are no UTF-8 are that UTF-16 when every unit is
 * below U+0800 (8-bit text read so lands in Hangul or CJK), else in the 8-bit code page they look like: windows-1256
 * when they hold an Arabic word there, else windows-1252. Never a replacement character, nor blank for text in any of
 * them. Only a title [cut] at [Mp4Boxes.MAX_TEXT_BYTES] may end in part of a UTF-8 character.
 */
private fun chapterText(bytes: ByteArray, cut: Boolean): String {
    fun marked(vararg mark: Int) = bytes.size >= mark.size && mark.indices.all { bytes[it].toInt() and 0xFF == mark[it] }
    val text = when {
        marked(0xFE, 0xFF) -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        marked(0xFF, 0xFE) -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        marked(0xEF, 0xBB, 0xBF) -> String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        else -> {
            val until = bytes.copyOf(bytes.indexOf(0).takeIf { it >= 0 } ?: bytes.size)
            val end = bytes.indexOfLast { it.toInt() != 0 } + 1
            val units = (end + 1) and -2
            // UTF-16 without a mark, every unit at most [top]. Of two orders that read, the one with more Latin-1:
            // little-endian "II" read big-endian is two CJK letters.
            fun wide(top: Int) = listOf(Charsets.UTF_16BE, Charsets.UTF_16LE).takeIf { units in 4..bytes.size }?.mapNotNull { order ->
                val chars = CharBuffer.allocate(units / 2)
                if (order.newDecoder().decode(ByteBuffer.wrap(bytes, 0, units), chars, true).isError) {
                    null
                } else {
                    String(chars.array(), 0, chars.position()).takeIf { text ->
                        text.all { it.code <= top && if (it.code <= 0xFF) it in ' '..'~' || it.code >= 0xA0 else it.isLetterOrDigit() || it.category.code[0] in "PMZ" } &&
                            text.filter { it.code > 0xFF && it.category.code[0] != 'M' }.map { it.code shr 8 }.distinct().size <= 1
                    }
                }
            }?.maxByOrNull { text -> text.count { it.code <= 0xFF } }
            val utf8 = CharBuffer.allocate(until.size)
            // A character cut at MAX_TEXT_BYTES is no sign of another code page.
            if (!Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(until), utf8, !cut).isError) {
                val eight = String(utf8.array(), 0, utf8.position())
                // Line breaks are text; another control, or a NUL before the end, is how UTF-16 without a mark reads as UTF-8.
                if (end <= until.size && eight.none { it < ' ' && it !in "\t\r\n\u000B\u000C" }) eight else wide(0xFFFF) ?: eight
            } else {
                // 8-bit text read as UTF-16 lands past U+07FF (Hangul, CJK), past the scripts written without a mark.
                wide(0x7FF) ?: run {
                    val arabic = String(until, WINDOWS_1256)
                    if (ARABIC_WORD.containsMatchIn(arabic)) arabic else String(until, WINDOWS_1252).takeUnless { '\uFFFD' in it } ?: String(until, Charsets.ISO_8859_1)
                }
            }
        }
    }
    return text.substringBefore('\u0000').replace(LINE_BREAKS, " ").trim()
}

/** The Arabic and Western 8-bit code pages of older Windows tools; ISO-8859-1 on a phone without them. */
private val WINDOWS_1256: Charset by lazy { if (Charset.isSupported("windows-1256")) charset("windows-1256") else Charsets.ISO_8859_1 }

private val WINDOWS_1252: Charset by lazy { if (Charset.isSupported("windows-1252")) charset("windows-1252") else Charsets.ISO_8859_1 }

/** Line breaks inside a title, read as one space. */
private val LINE_BREAKS = Regex("[\r\n\u000B\u000C]+")

/** Three Arabic letters in a row, harakat between them: a word, where Western text read in windows-1256 gives stray ones (accented capitals in a row aside). */
private val ARABIC_WORD = Regex("(?:[\u0621-\u063A\u0641-\u064A][\u064B-\u0652]*){3,}")

private fun ByteArray.u16(at: Int): Int = (this[at].toInt() and 0xFF shl 8) or (this[at + 1].toInt() and 0xFF)

private fun ByteArray.int(at: Int): Int = (u16(at) shl 16) or u16(at + 2)

private fun ByteArray.u32(at: Int): Long = int(at).toLong() and 0xFFFF_FFFFL

private fun ByteArray.long(at: Int): Long = u32(at) shl 32 or u32(at + 4)

private fun fourcc(type: String): Int = type.fold(0) { code, char -> code shl 8 or char.code }

private val MOOV = fourcc("moov")
private val MVHD = fourcc("mvhd")
private val TRAK = fourcc("trak")
private val TKHD = fourcc("tkhd")
private val TREF = fourcc("tref")
private val CHAP = fourcc("chap")
private val MDIA = fourcc("mdia")
private val MDHD = fourcc("mdhd")
private val HDLR = fourcc("hdlr")
private val MINF = fourcc("minf")
private val STBL = fourcc("stbl")
private val STTS = fourcc("stts")
private val STSZ = fourcc("stsz")
private val STZ2 = fourcc("stz2")
private val STSC = fourcc("stsc")
private val STCO = fourcc("stco")
private val CO64 = fourcc("co64")

/** The handlers of a track that holds chapter titles: QuickTime text, and Apple's subtitle tracks. */
private val TEXT_HANDLERS = setOf(fourcc("text"), fourcc("sbtl"), fourcc("subt"))

/** The handler of an audio track, whose `tref/chap` names the book's chapter track. */
private val SOUN = fourcc("soun")

/**
 * What makes a single file's kept chapters still its own ([BookEntry.chaptersStamp]): the reader's version, so that a
 * newer reader reads each file once again, then its size and change time.
 */
fun chaptersStamp(song: Song): String = "2:${song.sizeBytes}:${song.modifiedAt ?: 0}"

/** [book]'s chapters: a folder book's parts, or a single file's as read ([BookEntry.chapters]); none when not read yet. */
fun bookChapters(book: Book, state: BookState, library: Library): List<Chapter> = when (book.kind) {
    BookKind.FOLDER -> partChapters(book)
    BookKind.SINGLE -> state.entryOf(book, library)?.chapters.orEmpty()
}

/** A file's chapters as read, and how many more the file holds past those ([leftOut]: a QuickTime track is read only to [BookState.MAX_CHAPTERS]). */
data class ReadChapters(val chapters: List<Chapter>, val leftOut: Int = 0)

/** Reads a file's chapters: Media3 in the app ([Media3Chapters]), made up in tests. */
fun interface ChapterReader {
    /** The chapters of the file at [path], [durationMs] long; null when it could not be read. */
    suspend fun read(path: String, durationMs: Long): ReadChapters?
}

/**
 * Whether the player says [book] has no chapters: a single file without any kept, whose chapters could not be read
 * ([failed]: [BookChapters.failed]), or were read and none found in a file over an hour, where a book is expected to
 * have some. Not while they are still to be read.
 */
fun noChapters(book: Book, state: BookState, library: Library, failed: Set<String>): Boolean {
    if (book.kind != BookKind.SINGLE) return false
    val file = book.parts.single()
    val entry = state.entryOf(book, library)
    return entry?.chapters.isNullOrEmpty() && (book.id in failed || entry?.chaptersStamp == chaptersStamp(file) && file.durationMs > LONG_FILE_MS)
}

/** A file this long without chapters is worth a word: a book's chapters would be expected. */
private const val LONG_FILE_MS: Long = 3_600_000

/**
 * Keeps the single files' chapters in `books.json`: [ensure] reads a book's when they are not kept for its file as it is
 * now, once at a time, on [scope] ([reader] works off the main thread). A file that cannot be read keeps nothing and is
 * read again at the next [ensure]. Main thread.
 */
class BookChapters(private val store: BookStore, private val reader: ChapterReader, private val scope: CoroutineScope, private val log: (String) -> Unit = {}) {
    private val reading = HashSet<String>()

    private val failing = MutableStateFlow<Set<String>>(emptySet())

    /** The books whose file could not be read at the last try, until one works ([noChapters]). */
    val failed: StateFlow<Set<String>> = failing.asStateFlow()

    fun ensure(book: Book, library: Library) {
        if (book.kind != BookKind.SINGLE) return
        val file = book.parts.single()
        val stamp = chaptersStamp(file)
        if (store.state.value.entryOf(book, library)?.chaptersStamp == stamp || !reading.add(book.id)) return
        scope.launch {
            try {
                store.ready.first { it }
                if (store.state.value.entryOf(book, library)?.chaptersStamp == stamp) return@launch
                val read = reader.read(file.path, file.durationMs)
                if (read == null) {
                    // Nothing kept: read again the next time it is asked for.
                    log("books: chapters not read")
                    failing.update { it + book.id }
                    return@launch
                }
                failing.update { it - book.id }
                store.change { it.withChapters(book, stamp, read.chapters, library, read.leftOut) }
            } finally {
                reading.remove(book.id)
            }
        }
    }
}

/**
 * [ChapterReader] on its own thread: an MP4's QuickTime chapter track ([quickTimeChapters]), else what Media3's
 * MetadataRetriever reads (an MP4's Nero chpl, ID3 CHAP, Ogg comments). An m4b with both has its QuickTime chapters,
 * even when its chpl says otherwise: they are the ones Apple's players show and its tools write, with no 255-byte titles,
 * and a chpl is most often a copy written beside them. In the longer of the file's own length and MediaStore's
 * [durationMs], as either can be short and would leave the last chapters out; an mvhd over ten times MediaStore's is
 * broken, and left out.
 */
@OptIn(UnstableApi::class)
class Media3Chapters(private val context: Context, private val log: (String) -> Unit = {}) : ChapterReader {
    override suspend fun read(path: String, durationMs: Long): ReadChapters? = withContext(Dispatchers.IO) {
        try {
            val mp4 = Files.newByteChannel(File(path).toPath(), StandardOpenOption.READ).use(::quickTimeChapters)
            if (mp4.chapters.isEmpty()) {
                ReadChapters(media3Chapters(path, durationMs))
            } else {
                ReadChapters(chaptersOf(mp4.chapters, maxOf(mp4.durationMs?.takeIf { durationMs <= 0 || it <= 10 * durationMs } ?: 0, durationMs)), (mp4.count - BookState.MAX_CHAPTERS).coerceIn(0, Int.MAX_VALUE.toLong()).toInt())
            }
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
