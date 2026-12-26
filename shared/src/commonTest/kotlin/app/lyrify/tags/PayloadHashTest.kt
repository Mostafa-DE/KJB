package app.lyrify.tags

import app.lyrify.tags.TagFixtures.aac
import app.lyrify.tags.TagFixtures.aiff
import app.lyrify.tags.TagFixtures.audioPackets
import app.lyrify.tags.TagFixtures.chunk
import app.lyrify.tags.TagFixtures.flac
import app.lyrify.tags.TagFixtures.flacAudio
import app.lyrify.tags.TagFixtures.id3v1
import app.lyrify.tags.TagFixtures.id3v2
import app.lyrify.tags.TagFixtures.lameFrame
import app.lyrify.tags.TagFixtures.m4a
import app.lyrify.tags.TagFixtures.mp3
import app.lyrify.tags.TagFixtures.mp3Audio
import app.lyrify.tags.TagFixtures.ogg
import app.lyrify.tags.TagFixtures.oggPages
import app.lyrify.tags.TagFixtures.opusPackets
import app.lyrify.tags.TagFixtures.vorbisPackets
import app.lyrify.tags.TagFixtures.wav
import okio.Buffer
import okio.ByteString.Companion.toByteString
import okio.FileSystem
import okio.Path
import okio.SYSTEM
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The audio payload hash: one definition per format, unchanged by any retag (a bigger tag, a cover, padding, an Ogg
 * comment header that renumbers the pages) and changed by any change to the audio. Made-up files only (TagFixtures).
 */
class PayloadHashTest {
    private val folder = (FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-payload-${Random.nextLong().toULong()}").also { FileSystem.SYSTEM.createDirectories(it) }

    @AfterTest
    fun deleteFolder() = FileSystem.SYSTEM.deleteRecursively(folder)

    private fun file(name: String, bytes: ByteArray): Path = (folder / name).also { FileSystem.SYSTEM.write(it) { write(bytes) } }

    private fun payload(name: String, bytes: ByteArray): Payload? = PayloadHash.of(file(name, bytes))

    private fun bigTag(size: Int): ByteArray = Random(9).nextBytes(size)

    // MP3

    @Test
    fun `an MP3 retag keeps the payload whatever the ID3v2 version size padding or ID3v1 tag`() {
        val audio = mp3Audio()
        val before = payload("Paper Lantern.mp3", mp3(id3v2("TIT2 Paper Lantern".encodeToByteArray(), version = 3), audio))
        assertNotNull(before)
        assertEquals(AudioFormat.MP3, before.format)
        assertNull(before.layout)

        assertEquals(before, payload("v24.mp3", mp3(id3v2(bigTag(40_000), version = 4, padding = 1_024), audio)))
        assertEquals(before, payload("footer.mp3", mp3(id3v2(bigTag(300), version = 4, footer = true), audio)))
        assertEquals(before, payload("v1.mp3", mp3(id3v2(bigTag(10), version = 3), audio, v1 = id3v1())))
        assertEquals(before, payload("v1 other title.mp3", mp3(id3v2(bigTag(10), version = 3), audio, v1 = id3v1("Tin Roof"))))
        assertEquals(before, payload("no tag.mp3", mp3(tag = null, audio = audio)))
    }

    @Test
    fun `an MP3's APE tag before an ID3v1 tag or at the end is not part of its payload`() {
        val audio = mp3Audio()
        val before = payload("plain.mp3", mp3(audio = audio))
        val ape = TagFixtures.ape(mapOf("Title" to "Paper Lantern"), cover = bigTag(2_000))
        val other = TagFixtures.ape(mapOf("Title" to "Tin Roof", "KJB Only" to "kept"), cover = bigTag(5_000), header = true)
        assertEquals(before, payload("ape.mp3", mp3(audio = audio + ape)))
        assertEquals(before, payload("ape v1.mp3", mp3(audio = audio + ape, v1 = id3v1())))
        assertEquals(before, payload("other ape v1.mp3", mp3(audio = audio + other, v1 = id3v1())))
        // A footer whose size runs past the tag is not an APE tag's: the bytes stay in the payload.
        val broken = ape.copyOf().also { it[it.size - 32 + 12] = 0x7F; it[it.size - 32 + 15] = 0x7F }
        assertNotEquals(before, payload("broken ape.mp3", mp3(audio = audio + broken)))
    }

    @Test
    fun `an APE footer whose size items or header don't hold together is audio not a tag`() {
        val audio = mp3Audio()
        fun footer(size: Int, count: Int, flags: Int = 0): ByteArray = "APETAGEX".encodeToByteArray() +
            Buffer().writeIntLe(2000).writeIntLe(size).writeIntLe(count).writeIntLe(flags).writeLongLe(0).readByteArray()
        // A footer alone, claiming the audio before it as its items: those bytes stay in the payload.
        val bogus = footer(size = 2_000, count = 1)
        val changed = audio.copyOf().also { it[it.size - 500] = (it[it.size - 500] + 1).toByte() }
        assertNotNull(payload("a.mp3", mp3(audio = audio + bogus)))
        assertNotEquals(payload("a.mp3", mp3(audio = audio + bogus)), payload("b.mp3", mp3(audio = changed + bogus)))
        // A tag whose item count is wrong, or which claims a header that is not there, is not a tag either.
        val plain = payload("plain.mp3", mp3(audio = audio))
        val wrongCount = TagFixtures.ape(mapOf("Title" to "Paper Lantern", "Artist" to "Kit Calloway")).also { it[it.size - 32 + 16] = 3 }
        val noHeader = TagFixtures.ape(mapOf("Title" to "Paper Lantern")).also { it[it.size - 32 + 23] = 0x80.toByte() }
        assertNotEquals(plain, payload("count.mp3", mp3(audio = audio + wrongCount)))
        assertNotEquals(plain, payload("header.mp3", mp3(audio = audio + noHeader)))
        // A real tag with its header is still a tag.
        assertEquals(payload("plain.mp3", mp3(audio = audio)), payload("real.mp3", mp3(audio = audio + TagFixtures.ape(mapOf("Title" to "Tin Roof"), header = true))))
    }

    @Test
    fun `an MP3 audio change changes the payload`() {
        val audio = mp3Audio()
        val before = payload("a.mp3", mp3(audio = audio))
        val changed = audio.copyOf().also { it[2_000] = (it[2_000] + 1).toByte() }
        assertNotEquals(before, payload("b.mp3", mp3(audio = changed)))
        assertNotEquals(before, payload("c.mp3", mp3(audio = audio + mp3Audio(frames = 1, seed = 7))))
    }

    @Test
    fun `an mp3 file without MPEG audio has no payload so it is never changed`() {
        assertNull(payload("empty.mp3", ByteArray(0)))
        assertNull(payload("tag only.mp3", id3v2(bigTag(100))))
        assertNull(payload("garbage.mp3", id3v2(bigTag(100)) + Random(1).nextBytes(70_000).map { (it.toInt() and 0x7F).toByte() }.toByteArray()))
        assertNull(payload("short tag.mp3", "ID3".encodeToByteArray() + byteArrayOf(3, 0, 0, 0x7F, 0x7F, 0x7F, 0x7F) + mp3Audio()))
    }

    // FLAC

    @Test
    fun `a LAME header gives the encoder delay and padding`() {
        val audio = mp3Audio()
        assertEquals(Mp3Gapless(576, 1_234), PayloadHash.mp3Gapless(file("Paper Lantern.mp3", mp3(audio = lameFrame(576, 1_234) + audio))))
        // FFmpeg's tag after an Xing header holding only its frame count, with no ID3v2 tag.
        assertEquals(Mp3Gapless(1_105, 2), PayloadHash.mp3Gapless(file("Tin Roof.mp3", mp3(tag = null, audio = lameFrame(1_105, 2, encoder = "Lavf58.76", id = "Xing", flags = 0x01) + audio))))
        // Mono MPEG-1 and stereo MPEG-2 frames have shorter side info before the header.
        val mono = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0xC0.toByte())
        assertEquals(Mp3Gapless(576, 4_095), PayloadHash.mp3Gapless(file("mono.mp3", mp3(audio = lameFrame(576, 4_095, header = mono, sideInfo = 17) + audio))))
        val mpeg2 = byteArrayOf(0xFF.toByte(), 0xF3.toByte(), 0x90.toByte(), 0x00)
        assertEquals(Mp3Gapless(4_095, 0), PayloadHash.mp3Gapless(file("mpeg2.mp3", mp3(audio = lameFrame(4_095, 0, header = mpeg2, sideInfo = 17) + audio))))
    }

    @Test
    fun `a LAME header is read in every first frame layout`() {
        val audio = mp3Audio()
        val tag = "TIT2 Paper Lantern".encodeToByteArray()
        // A frame with a CRC (`lame -p`): LAME writes the header where it goes without one, and LAME, FFmpeg and Media3 read it there.
        val crc = byteArrayOf(0xFF.toByte(), 0xFA.toByte(), 0x90.toByte(), 0x00)
        assertEquals(Mp3Gapless(576, 1_234), PayloadHash.mp3Gapless(file("crc.mp3", mp3(audio = lameFrame(576, 1_234, header = crc) + audio))))
        val mpeg2Mono = byteArrayOf(0xFF.toByte(), 0xF3.toByte(), 0x90.toByte(), 0xC0.toByte())
        assertEquals(Mp3Gapless(1_105, 7), PayloadHash.mp3Gapless(file("mpeg2 mono.mp3", mp3(audio = lameFrame(1_105, 7, header = mpeg2Mono, sideInfo = 9) + audio))))
        // Frame count and TOC only: 4 and 100 bytes before the LAME tag.
        assertEquals(Mp3Gapless(576, 33), PayloadHash.mp3Gapless(file("toc.mp3", mp3(audio = lameFrame(576, 33, flags = 0x05) + audio))))
        assertEquals(Mp3Gapless(576, 1_234), PayloadHash.mp3Gapless(file("footer.mp3", mp3(tag = id3v2(tag, version = 4, footer = true), audio = lameFrame(576, 1_234) + audio))))
        assertEquals(Mp3Gapless(576, 1_234), PayloadHash.mp3Gapless(file("extended.mp3", mp3(tag = id3v2(tag, extended = true), audio = lameFrame(576, 1_234) + audio))))
    }

    @Test
    fun `a LAME header after bytes that look like a frame start is still read`() {
        // A JPEG's APP2 marker left before the first frame reads as an MPEG-2.5 Layer III header.
        val junk = byteArrayOf(0xFF.toByte(), 0xE2.toByte(), 0x00, 0x10) + ByteArray(12)
        assertEquals(Mp3Gapless(576, 1_234), PayloadHash.mp3Gapless(file("junk.mp3", mp3(audio = junk + lameFrame(576, 1_234) + mp3Audio()))))
    }

    @Test
    fun `a LAME header reads alike with MPEG-2_5 or a free-format frame and with tags or a cut frame at the end`() {
        val audio = mp3Audio()
        val mpeg25 = byteArrayOf(0xFF.toByte(), 0xE3.toByte(), 0x80.toByte(), 0x00)
        assertEquals(Mp3Gapless(576, 1_234), PayloadHash.mp3Gapless(file("mpeg2.5.mp3", mp3(audio = lameFrame(576, 1_234, header = mpeg25, sideInfo = 17) + audio))))
        val freeFormat = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x00, 0x00)
        assertEquals(Mp3Gapless(576, 1_234), PayloadHash.mp3Gapless(file("free.mp3", mp3(audio = lameFrame(576, 1_234, header = freeFormat) + audio))))
        assertEquals(Mp3Gapless(576, 1_234), PayloadHash.mp3Gapless(file("v1.mp3", mp3(audio = lameFrame(576, 1_234) + audio, v1 = id3v1()))))
        assertEquals(Mp3Gapless(576, 1_234), PayloadHash.mp3Gapless(file("ape.mp3", mp3(audio = lameFrame(576, 1_234) + audio, v1 = TagFixtures.ape(mapOf("Title" to "Paper Lantern"))))))
        assertEquals(Mp3Gapless(576, 1_234), PayloadHash.mp3Gapless(file("cut.mp3", mp3(audio = (lameFrame(576, 1_234) + audio).copyOf(TagFixtures.MP3_FRAME_BYTES * 5 + 100)))))
    }

    @Test
    fun `the first Xing or Info header decides and a later LAME tag is not read`() {
        // As Media3 reads only the first frame: another encoder's Info header, then a LAME frame later on.
        assertNull(PayloadHash.mp3Gapless(file("other first.mp3", mp3(audio = lameFrame(576, 1_234, encoder = "Xing1.5") + mp3Audio(frames = 2) + lameFrame(1_105, 2) + mp3Audio()))))
    }

    @Test
    fun `two songs joined are not trimmed by the second one's LAME tag when the first one's Xing header has none`() {
        val joined = lameFrame(576, 1_234, encoder = "", id = "Xing") + mp3Audio(frames = 3) + lameFrame(1_105, 2) + mp3Audio(frames = 3, seed = 4)
        assertNull(PayloadHash.mp3Gapless(file("joined.mp3", mp3(audio = joined))))
    }

    @Test
    fun `an MP3 without a LAME header is not trimmed`() {
        assertNull(PayloadHash.mp3Gapless(file("plain.mp3", mp3())))
        // An Xing header whose encoder is neither LAME nor FFmpeg holds no delay or padding.
        assertNull(PayloadHash.mp3Gapless(file("other.mp3", mp3(audio = lameFrame(576, 1_234, encoder = "Xing1.5") + mp3Audio()))))
        // LAME's name where its tag would be, in a frame with no Xing or Info header (Fraunhofer's VBRI).
        assertNull(PayloadHash.mp3Gapless(file("vbri.mp3", mp3(audio = lameFrame(576, 1_234, id = "VBRI") + mp3Audio()))))
        // A Layer II frame has no side info, so no LAME tag where Layer III's would be.
        val layer2 = byteArrayOf(0xFF.toByte(), 0xFD.toByte(), 0x90.toByte(), 0x00)
        assertNull(PayloadHash.mp3Gapless(file("layer 2.mp3", mp3(audio = lameFrame(576, 1_234, header = layer2) + mp3Audio()))))
        assertNull(PayloadHash.mp3Gapless(file("no audio.mp3", mp3(audio = ByteArray(2_000)))))
        assertNull(PayloadHash.mp3Gapless(file("Paper Lantern.flac", flac())))
    }

    @Test
    fun `a FLAC retag keeps the payload with any comment cover padding ID3 prefix or ID3v1 tag`() {
        val audio = flacAudio()
        val before = payload("Paper Lantern.flac", flac(audio = audio))
        assertEquals(AudioFormat.FLAC, before?.format)

        assertEquals(before, payload("cover.flac", flac(comment = bigTag(5_000), picture = bigTag(300_000), padding = 4_096, audio = audio)))
        assertEquals(before, payload("no padding.flac", flac(padding = 0, audio = audio)))
        assertEquals(before, payload("id3.flac", flac(audio = audio, id3Prefix = id3v2(bigTag(50)), v1 = id3v1())))
    }

    @Test
    fun `a FLAC audio change changes the payload and a broken FLAC has none`() {
        val audio = flacAudio()
        val before = payload("a.flac", flac(audio = audio))
        assertNotEquals(before, payload("b.flac", flac(audio = audio.copyOf().also { it[100] = (it[100] + 1).toByte() })))
        assertNull(payload("no magic.flac", flac(audio = audio).copyOfRange(4, 500)))
        assertNull(payload("no frames.flac", flac(audio = byteArrayOf(1, 2, 3, 4))))
        assertNull(payload("cut.flac", flac(audio = audio, picture = bigTag(10_000)).copyOf(2_000)))
    }

    // M4A

    @Test
    fun `an M4A retag keeps the payload and the chunk layout moov before or after mdat 32 or 64-bit offsets`() {
        val audio = Random(3).nextBytes(3_000)
        for (co64 in listOf(false, true)) {
            for (moovFirst in listOf(true, false)) {
                val before = payload("a.m4a", m4a(audio = audio, moovFirst = moovFirst, co64 = co64))
                assertEquals(AudioFormat.M4A, before?.format)
                assertNotNull(before?.layout)
                // A bigger ilst moves mdat when moov comes first; the offsets moved with it.
                assertEquals(before, payload("b.m4a", m4a(tags = bigTag(20_000), audio = audio, moovFirst = moovFirst, co64 = co64)), "co64=$co64 moovFirst=$moovFirst")
            }
        }
    }

    @Test
    fun `chunk offsets that no longer point at the same mdat bytes change the layout`() {
        val audio = Random(3).nextBytes(3_000)
        val before = payload("a.m4a", m4a(audio = audio))!!
        val shifted = payload("b.m4a", m4a(audio = audio, offsetShift = 16))
        assertEquals(before.sha256, shifted?.sha256)
        assertNotEquals(before.layout, shifted?.layout)
        // An offset outside mdat: not a file KJB can check, so none.
        assertNull(payload("c.m4a", m4a(audio = audio, offsetShift = 100_000)))
    }

    @Test
    fun `an M4A audio change changes the payload and a fragmented or broken one has none`() {
        val audio = Random(3).nextBytes(3_000)
        val before = payload("a.m4a", m4a(audio = audio))
        assertNotEquals(before?.sha256, payload("b.m4a", m4a(audio = audio.copyOf().also { it[10] = 0 }.also { it[11] = 1 }))?.sha256)
        assertNull(payload("fragmented.m4a", m4a(audio = audio) + TagFixtures.box("moof", ByteArray(20))))
        assertNull(payload("no moov.m4a", TagFixtures.box("ftyp", ByteArray(8)) + TagFixtures.box("mdat", audio)))
        assertNull(payload("cut.m4a", m4a(audio = audio).copyOf(500)))
    }

    // Ogg Vorbis and Opus

    @Test
    fun `an Ogg Vorbis comment header that grows over several pages renumbers them and keeps the payload`() {
        val audio = audioPackets()
        val small = ogg(vorbisPackets(audio = audio), headers = 3)
        val grown = ogg(vorbisPackets(comment = bigTag(150_000), audio = audio), headers = 3)
        assertTrue(oggPages(grown) > oggPages(small) + 1, "the comment spans more pages")

        val before = payload("Paper Lantern.ogg", small)
        assertEquals(AudioFormat.OGG_VORBIS, before?.format)
        assertEquals(before, payload("grown.ogg", grown))
    }

    @Test
    fun `an Opus comment header that grows keeps the payload an audio change does not`() {
        val audio = audioPackets()
        val before = payload("Paper Lantern.opus", ogg(opusPackets(audio = audio), headers = 2))
        assertEquals(AudioFormat.OPUS, before?.format)
        assertEquals(before, payload("grown.opus", ogg(opusPackets(comment = bigTag(70_000), audio = audio), headers = 2)))

        val changed = audio.map { it.copyOf() }.also { it[5][3] = (it[5][3] + 1).toByte() }
        assertNotEquals(before, payload("changed.opus", ogg(opusPackets(audio = changed), headers = 2)))
        // The same bytes cut into other packets: other audio.
        val joined = listOf(audio[0] + audio[1]) + audio.drop(2)
        assertNotEquals(before, payload("joined.opus", ogg(opusPackets(audio = joined), headers = 2)))
    }

    // Slices, for Duplicates' prefilter

    @Test
    fun `a payload slice hashes the start of the audio only the same through a retag in every format`() {
        val mp3Audio = mp3Audio(frames = 40)
        val audio = audioPackets()
        val copies = listOf(
            "a.mp3" to mp3(id3v2("TIT2 Paper Lantern".encodeToByteArray()), mp3Audio) to ("b.mp3" to mp3(id3v2(bigTag(9_000), version = 4), mp3Audio, v1 = id3v1())),
            "a.flac" to flac() to ("b.flac" to flac(comment = bigTag(5_000), padding = 900)),
            "a.m4a" to m4a() to ("b.m4a" to m4a(tags = bigTag(4_000), moovFirst = false)),
            "a.ogg" to ogg(vorbisPackets(audio = audio), headers = 3) to ("b.ogg" to ogg(vorbisPackets(comment = bigTag(150_000), audio = audio), headers = 3)),
            "a.opus" to ogg(opusPackets(audio = audio), headers = 2) to ("b.opus" to ogg(opusPackets(comment = bigTag(70_000), audio = audio), headers = 2)),
        )
        for ((first, second) in copies) {
            val a = file(first.first, first.second)
            val b = file(second.first, second.second)
            val sliceA = PayloadHash.slice(a, 100)!!
            assertEquals(sliceA, PayloadHash.slice(b, 100), first.first)
            assertFalse(sliceA.whole, first.first)
            assertEquals(PayloadHash.of(a)!!.format, sliceA.format, first.first)
            assertNotEquals(PayloadHash.of(a)!!.sha256, sliceA.sha256, first.first)
            // A slice as long as the audio is the whole payload hash.
            val whole = PayloadHash.slice(a, Long.MAX_VALUE)!!
            assertTrue(whole.whole, first.first)
            assertEquals(PayloadHash.of(a)!!.sha256, whole.sha256, first.first)
        }
        assertNull(PayloadHash.slice(file("text.mp3", "not audio".encodeToByteArray()), 100))
    }

    @Test
    fun `Opus in an ogg file is Opus and a second stream no audio or no Ogg pages means no payload`() {
        assertEquals(AudioFormat.OPUS, payload("opus.ogg", ogg(opusPackets(), headers = 2))?.format)
        assertNull(payload("two streams.ogg", ogg(vorbisPackets(), headers = 3, secondSerialAt = 2)))
        assertNull(payload("headers only.opus", ogg(opusPackets(audio = emptyList()), headers = 2)))
        assertNull(payload("unknown codec.ogg", ogg(listOf("Speex   ".encodeToByteArray(), ByteArray(10)) + audioPackets(), headers = 2)))
        assertNull(payload("cut.ogg", ogg(vorbisPackets(), headers = 3).let { it.copyOf(it.size - 30) }))
        assertNull(payload("garbage.ogg", Random(2).nextBytes(2_000)))
    }

    // The allowlist

    @Test
    fun `only MP3 FLAC M4A Ogg Vorbis and Opus files have a payload`() {
        assertEquals(setOf("mp3", "flac", "m4a", "ogg", "opus"), AudioFormat.EXTENSIONS)
        assertEquals(AudioFormat.MP3, payload("CAPS.MP3", mp3())?.format)
        // MP3 audio under another name: never changed, even though TagLib could open it.
        for (name in listOf("song.wav", "song.mp2", "song.aac", "song.m4b", "song.mp4", "song.wma", "song.ape", "song", "song.mp3.txt")) {
            assertNull(payload(name, mp3()), name)
        }
        assertNull(PayloadHash.of(folder / "missing.mp3"))
    }

    @Test
    fun `a WAV and an AIFF and an AAC are told by their sound whatever their tags and have no payload`() {
        fun sound(name: String, bytes: ByteArray): String? = file(name, bytes).let { path -> PayloadHash.sound(path.name, { PayloadHash.handle(path) }) }
        val other = Random(8).nextBytes(2_001)
        val songs = listOf(
            Triple("a.wav", wav(), listOf(wav("Tin Roof of Auk"), wav() + bigTag(9), wav() + ByteArray(9))) to listOf(wav(audio = other), wav(rate = 48_000)),
            Triple("a.aif", aiff(), listOf(aiff("Tin Roof of Auk"))) to listOf(aiff(audio = other), aiff(rate = 48_000)),
            Triple("a.AIFF", aiff(form = "AIFC"), listOf(aiff("Tin Roof of Auk", form = "AIFC"))) to listOf(aiff(audio = other, form = "AIFC")),
            Triple("a.aac", aac(), listOf(aac("Tin Roof of Auk"))) to listOf(aac(audio = other)),
        )
        for ((song, others) in songs) {
            val (name, bytes, retagged) = song
            val sound = assertNotNull(sound(name, bytes), name)
            retagged.forEach { assertEquals(sound, sound(name, it), name) }
            others.forEach { assertNotEquals(sound, assertNotNull(sound(name, it), name), name) }
            assertNull(payload(name, bytes), name)
        }
    }

    @Test
    fun `a WAV or AIFF or AAC that is not whole and any other file has no sound of its own`() {
        val cut = wav().let { it.copyOf(it.size / 2) }
        val noSound = chunk("RIFF", "WAVE".encodeToByteArray() + chunk("LIST", ByteArray(40), true), true)
        val noLength = chunk("FORM", "AIFF".encodeToByteArray() + chunk("COMM", ByteArray(18), false) + chunk("SSND", ByteArray(0), false), false)
        val files = listOf("cut.wav" to cut, "no sound.wav" to noSound, "unfinished.wav" to wav(audio = ByteArray(0)) + ByteArray(90),
            "unfinished.aiff" to aiff(audio = ByteArray(0)) + ByteArray(90), "no length.aiff" to noLength + ByteArray(90), "aiff.wav" to aiff(), "wav.aiff" to wav(), "empty.wav" to ByteArray(0), "text.aac" to "not audio".encodeToByteArray(),
            "layer 3.aac" to mp3(), "a.mp3" to wav(), "a.lrc" to wav())
        assertEquals(emptyList(), files.filter { (name, bytes) -> file(name, bytes).let { path -> PayloadHash.sound(name, { PayloadHash.handle(path) }) } != null }.map { it.first })
        assertNull(PayloadHash.sound("missing.wav", { PayloadHash.handle(folder / "missing.wav") }))
    }

    // Frozen before the Okio port (T-A6b-2): a change to any byte layout or to the hex fails these.

    @Test
    fun `the fixtures build the same bytes as before the move to shared T-A6b-2`() {
        fun sha(bytes: ByteArray) = bytes.toByteString().sha256().hex()
        fun List<ByteArray>.joined() = fold(ByteArray(0)) { all, packet -> all + packet }
        val built = mapOf(
            "mp3Audio" to mp3Audio(), "id3v2" to id3v2("TIT2 Paper Lantern".encodeToByteArray()), "id3v1" to id3v1(),
            "ape" to TagFixtures.ape(mapOf("Title" to "Paper Lantern"), cover = byteArrayOf(1, 2, 3), header = true), "mp3" to mp3(),
            "flacAudio" to flacAudio(), "flac" to flac(), "box" to TagFixtures.box("free", byteArrayOf(1, 2)), "m4a" to m4a(),
            "vorbisPackets" to vorbisPackets().joined(), "opusPackets" to opusPackets().joined(), "audioPackets" to audioPackets().joined(),
            "ogg" to ogg(vorbisPackets(), headers = 3),
        ).mapValues { sha(it.value) }
        assertEquals(
            mapOf(
                "mp3Audio" to "860097382631e937cedcf46179d25ee662b6fd306f33d40bf9981ea3b4c1b830",
                "id3v2" to "4300249b6788302312a437db7189df746beb7152f599a99d8bb11bcee3f46990",
                "id3v1" to "a4409add3ab5c68e396d67f8d3e4599b25713be7119ec4b11a9f815d409bd0a9",
                "ape" to "f28866db46010d49218468b2cf10805953c7112df134be0a8f55a1fc6b481dcb",
                "mp3" to "5fbdae3fd69fd3fee04fb43e1f0f4cec7be90839708ea2dfd72006213ea5c86e",
                "flacAudio" to "1d0b4f79144f91a28fdcd627625271b2185a73b36ca4210b36068d5ed4222b3d",
                "flac" to "311a826fbee2d914ab5f79e65dbc060f2f9b11c405661955efd17c96db21bdd3",
                "box" to "e673765383e7fb06234556eafb3ce3c1ba169db43784567acbc4db1f60b557b0",
                "m4a" to "176424927c47875ae78da0c3179f178cdb24e1e2d53f410c737b89f55cc2ba56",
                "vorbisPackets" to "20565a1d52629b2dd8eaa1be4e5861df5b89cbbe2b3aa9c5d7bb9f78ed51fc3e",
                "opusPackets" to "9c268077426639203d07f4b919fbd378d86420990afef2436b3b79beccdb2b99",
                "audioPackets" to "f669cccfb1411fde792ae10f455daead1236bd668a5c0bf0e87cf5bff9d6f518",
                "ogg" to "e7c80548528671c99d953c82eb2a10fbaa667921c7b24356ff7c3425afc91e70",
            ),
            built,
        )
        assertEquals(12, oggPages(ogg(vorbisPackets(), headers = 3)))
        assertEquals(
            mapOf(
                "id3.mp3" to "fedfca8399d1f93c0741487d4e53f88faaa7612de8d404f7d6dda97857ebc31a",
                "unsync.mp3" to "31b023b8b6a50ded3cca0e16563c79849a7db4f827af636469d3086fd8f327dd",
                "ape.mp3" to "60fe681f520ff3515d815764ee4529509bc1814b6a05b0b0159c6a94816d2510",
                "two-mdat.m4a" to "f28f2ebad7f50af0d49cf4ba734d6faf3d10fd8de6ea52659cfedd93f6238d18",
                "co64.m4a" to "4d39610654f9694a23da9fa0603c0862c30b51db08d1eefca65467e5753f23c0",
                "fragmented.m4a" to "1eded7084029d9e154d0549e55068cb61db485364aa5dd459b5cf7996c15f99b",
                "id3.flac" to "78710d17939fcd2657a4ac9909536e1aede2087c470367f1d24d628d6ca0055e",
                "vorbis.ogg" to "89edbe07c8a14afdfcd9c9b52b8dc2f7cdc086c838d7d381fcbf1a5600f62e86",
                "opus.opus" to "4c916ff5078fdc873f4aed9211c000023f2f5234cc82eec6f4742a70a0a702ee",
                "two-streams.ogg" to "b492409ceb53866d68eb8bff25a02367e1239972c2c10e2f09dcbe84647d0476",
                "notes.wav" to "29f5a9276c390d0b792e9e705147ad3f9db9466f64030c3ef07ac0869b10e6ac",
            ),
            TagFixtures.edges().mapValues { sha(it.value) },
        )
    }

    @Test
    fun `every payload edge hashes as before the move to shared T-A6b-2`() {
        val hashed = TagFixtures.edges().mapValues { (name, bytes) ->
            val path = file(name, bytes)
            assertEquals(bytes.toByteString().sha256().hex(), PayloadHash.fileSha256(path), name)
            PayloadHash.of(path)?.let { listOf(it.format.name, it.sha256, it.layout, PayloadHash.slice(path, 100)!!.sha256) }
        }
        assertEquals(
            mapOf(
                "id3.mp3" to listOf("MP3", "f768af51942150af3675725a10b50f186c48b19a5336688e29b3f14524c8ff12", null, "9c56a7dde5fee7ff8e89b9052843de16829688c87ab0dabba3070217a211446f"),
                "unsync.mp3" to listOf("MP3", "f768af51942150af3675725a10b50f186c48b19a5336688e29b3f14524c8ff12", null, "9c56a7dde5fee7ff8e89b9052843de16829688c87ab0dabba3070217a211446f"),
                "ape.mp3" to listOf("MP3", "f768af51942150af3675725a10b50f186c48b19a5336688e29b3f14524c8ff12", null, "9c56a7dde5fee7ff8e89b9052843de16829688c87ab0dabba3070217a211446f"),
                "two-mdat.m4a" to listOf("M4A", "bebccb6ab29311510cd6762fbc055f3efe87dc6dd6b4ac6ba74b4d87c166b551", "aea50a8f9211a432475590122d60f6a6458b291d1b8adecf677b26d5bbcd8b65", "bac4ec1f360c659e3c25a17267c434db97d6ab83d24506fb8f35948c8208bfe3"),
                "co64.m4a" to listOf("M4A", "c4f9a9709b8dd4b03f4811efa4949b92b4d5c97cbf53e7bd9e3baf54b027741a", "aea50a8f9211a432475590122d60f6a6458b291d1b8adecf677b26d5bbcd8b65", "bac4ec1f360c659e3c25a17267c434db97d6ab83d24506fb8f35948c8208bfe3"),
                "fragmented.m4a" to null,
                "id3.flac" to listOf("FLAC", "1d0b4f79144f91a28fdcd627625271b2185a73b36ca4210b36068d5ed4222b3d", null, "d3238679b84e0892045a7e08189f93e68b9e6d900cc6c4781e9639383749e53d"),
                "vorbis.ogg" to listOf("OGG_VORBIS", "94b4e139c4b07c802c47da00e6755d96ef0afbbe059cafb9779b5da82f1f0cc5", null, "4a2a0d8ea56c6749292421cfaeff9a8368db47a01d8e7c2ec73a96407740687b"),
                "opus.opus" to listOf("OPUS", "94b4e139c4b07c802c47da00e6755d96ef0afbbe059cafb9779b5da82f1f0cc5", null, "4a2a0d8ea56c6749292421cfaeff9a8368db47a01d8e7c2ec73a96407740687b"),
                "two-streams.ogg" to null,
                "notes.wav" to null,
            ),
            hashed,
        )
        // The second stream starts past the slice, so the slice still has one.
        assertEquals("4a2a0d8ea56c6749292421cfaeff9a8368db47a01d8e7c2ec73a96407740687b", PayloadHash.slice(file("b.ogg", TagFixtures.edges().getValue("two-streams.ogg")), 100)?.sha256)
        assertNull(PayloadHash.slice(file("b.m4a", TagFixtures.edges().getValue("fragmented.m4a")), 100))
    }

    @Test
    fun `an APE tag with a header is not part of the payload as before the move to shared A6b council r1 Grok P3-1`() {
        val tag = TagFixtures.ape(mapOf("Title" to "Paper Lantern", "Artist" to "Kit Calloway"), header = true)
        val bytes = mp3(id3v2("TIT2 Paper Lantern".encodeToByteArray()), mp3Audio(frames = 40), v1 = tag + id3v1())
        assertEquals(Payload(AudioFormat.MP3, "f768af51942150af3675725a10b50f186c48b19a5336688e29b3f14524c8ff12"), payload("ape header.mp3", bytes))
    }

    @Test
    fun `an mdat with a 64-bit size hashes as before the move to shared A6b council r1 Opus P3-1`() {
        // co64.m4a's audio and chunks behind a 16-byte mdat header (size 1, then the size in 8 bytes).
        val plain = m4a(moovFirst = false, offsetShift = 8)
        val bytes = plain.copyOf(24) + Buffer().writeInt(1).write("mdat".encodeToByteArray()).writeLong(16L + 3_000).readByteArray() + plain.copyOfRange(32, plain.size)
        assertEquals(
            Payload(AudioFormat.M4A, "c4f9a9709b8dd4b03f4811efa4949b92b4d5c97cbf53e7bd9e3baf54b027741a", "aea50a8f9211a432475590122d60f6a6458b291d1b8adecf677b26d5bbcd8b65"),
            payload("largesize.m4a", bytes),
        )
    }

    @Test
    fun `a chunk in the second mdat is placed after the first one's audio as before the move to shared A6b council r1 Opus P3-2`() {
        // two-mdat.m4a with its chunks 1,008 bytes on: the last one starts the second mdat, place 3,000.
        val bytes = m4a(offsetShift = 1_008) + TagFixtures.box("mdat", Random(8).nextBytes(500))
        assertEquals(
            Payload(AudioFormat.M4A, "bebccb6ab29311510cd6762fbc055f3efe87dc6dd6b4ac6ba74b4d87c166b551", "06930e81d909c886cd14b811828657c9d5e07e556f31629302577937f0220b09"),
            payload("second mdat.m4a", bytes),
        )
    }

    @Test
    fun `the whole-file hash is the SHA-256 of every byte`() {
        val path = file("a.mp3", "abc".encodeToByteArray())
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", PayloadHash.fileSha256(path))
    }
}
