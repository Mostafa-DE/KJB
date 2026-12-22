package app.lyrify.huddle

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import app.lyrify.ui.picture
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.SecureRandom
import kotlin.random.Random

/**
 * Huddle's photos (4.3, av1) between made-up phones on one fake server: yours told in your profile to friends whose KJB
 * shows it, kept as a file under the friend's id, taken back, never to a KJB 4.2, a picture that does not open ignored,
 * a friend who goes takes theirs, and a backup brings them back. Real JPEGs of made-up pictures, decoded as a phone does.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class HuddlePhotosTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val server = FakeServer()
    private val host = "kjb-huddle.up.railway.app"
    private val now = 1_700_000_000_000L
    private val random = SecureRandom()
    private val histories = ArrayList<JdbcHuddleLog>()

    @After
    fun close() = histories.forEach(JdbcHuddleLog::close)

    private class Phone(val huddle: Huddle, val state: MemoryHuddle, val photos: HuddlePhotos, val dir: File)

    private fun TestScope.phone(name: String?, dir: File = folder.newFolder()): Phone {
        server.clock = { now + testScheduler.currentTime }
        val state = MemoryHuddle(HuddleState(name = name))
        val photos = tempPhotos(dir)
        val huddle = Huddle(state, server, host, listOf(host), { now + testScheduler.currentTime }, random, backgroundScope, JdbcHuddleLog().also(histories::add), photos = photos, opens = { it.picture != null })
        return Phone(huddle, state, photos, dir)
    }

    /** Wren invites Juniper, Juniper accepts, Wren's KJB sees the join: each as the other's friend. */
    private suspend fun friends(wren: Phone, juniper: Phone): Pair<Friend, Friend> {
        val link = (wren.huddle.invite(null) as Invited.Link).text
        val accepted = juniper.huddle.accept(checkNotNull(juniper.huddle.parse(link))) as Accepted.Joined
        assertTrue(wren.huddle.sync())
        return wren.state.now.friends.single() to accepted.friend
    }

    /** A made-up picture [px] square, bands of colour with a little noise, as a JPEG of a phone's camera. */
    private fun picture(px: Int, seed: Int = 1, quality: Int = 70): ByteArray {
        val noise = Random(seed)
        val pixels = IntArray(px * px) { at ->
            val x = at % px
            val y = at / px
            val r = (x * 255 / px + noise.nextInt(16)).coerceAtMost(255)
            val g = (y * 255 / px + noise.nextInt(16)).coerceAtMost(255)
            val b = (if ((x / (px / 4 + 1) + y / (px / 4 + 1)) % 2 == 0) 200 else 60) + noise.nextInt(16)
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        val bitmap = Bitmap.createBitmap(pixels, px, px, Bitmap.Config.ARGB_8888)
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()
    }

    private fun photo(seed: Int = 1): NowCover = NowCover(picture(Messages.PHOTO_PX, seed)).also { assertTrue("${it.jpeg.size} bytes", it.jpeg.size <= Messages.PHOTO_MAX_BYTES) }

    @Test
    fun `your photo goes to a friend in your profile, kept there as a file under your id as they know you, and taken back when you remove it`() = runTest {
        val wren = phone("Wren")
        val juniper = phone("Juniper")
        val (_, wrenOnJuniper) = friends(wren, juniper)
        val mine = photo()
        assertTrue(wren.huddle.setPhoto(mine))
        assertArrayEquals(mine.jpeg, wren.photos.shown.value[HuddlePhotos.OWN]?.jpeg)
        assertTrue(juniper.huddle.sync())
        assertArrayEquals(mine.jpeg, juniper.photos.shown.value[wrenOnJuniper.id]?.jpeg)
        // On the phone's storage, not in huddle.json: a KJB started again reads it back.
        assertFalse(HuddleJson.encode(juniper.state.now).contains(HuddleCrypto.encode(mine.jpeg)))
        assertArrayEquals(mine.jpeg, tempPhotos(juniper.dir).load()[wrenOnJuniper.id]?.jpeg)
        assertArrayEquals(mine.jpeg, tempPhotos(wren.dir).load()[HuddlePhotos.OWN]?.jpeg)

        assertTrue(wren.huddle.setPhoto(null))
        assertNull(wren.photos.shown.value[HuddlePhotos.OWN])
        assertTrue(juniper.huddle.sync())
        assertNull("their face keeps its letter again", juniper.photos.shown.value[wrenOnJuniper.id])
        assertTrue(tempPhotos(juniper.dir).load().isEmpty())
        assertTrue(tempPhotos(wren.dir).load().isEmpty())
    }

    @Test
    fun `a new name goes with your photo, and a friend who joins gets it with your profile, wake-up address or not`() = runTest {
        val wren = phone("Wren")
        val juniper = phone("Juniper")
        val mine = photo(2)
        assertTrue(juniper.huddle.setPhoto(mine))
        // Neither phone has a wake-up address: the joiner's profile goes for the photo alone.
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        // The joiner's profile goes as the join is kept, beside the join's own steps.
        runCurrent()
        assertTrue(wren.huddle.sync())
        assertArrayEquals(mine.jpeg, wren.photos.shown.value[juniperOnWren.id]?.jpeg)
        val wrens = photo(3)
        assertTrue(wren.huddle.setPhoto(wrens))
        assertTrue(juniper.huddle.sync())
        assertTrue(wren.huddle.setName("Wren Vale"))
        assertTrue(juniper.huddle.sync())
        assertEquals("Wren Vale", juniper.state.now.friends.single().name)
        assertArrayEquals("a new name keeps the photo", wrens.jpeg, juniper.photos.shown.value[wrenOnJuniper.id]?.jpeg)
    }

    @Test
    fun `a friend on KJB 4_2 gets your profile without the photo, and once their KJB tells 4_3 they get it`() = runTest {
        val wren = phone("Wren")
        val juniper = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        wren.state.change { state -> state.copy(friends = state.friends.map { it.copy(level = Messages.FILE_LEVEL) }) }
        val mine = photo()
        assertTrue(wren.huddle.setPhoto(mine))
        val sent = server.waiting(juniperOnWren.outBox).map { HuddleCrypto.open(HuddleCrypto.decode(juniperOnWren.outKey)!!, HuddleCrypto.decode(it.data)!!, juniperOnWren.outBox.encodeToByteArray())!! }
        assertTrue(sent.isNotEmpty())
        assertTrue("4.2 cannot show it: no photo goes", sent.map(Messages::decode).filterIsInstance<Message.Profile>().all { it.photo == null })
        assertTrue(juniper.huddle.sync())
        assertNull(juniper.photos.shown.value[wrenOnJuniper.id])
        // Juniper's KJB updated: its next profile tells level 3, and Wren's answer carries the photo.
        assertTrue(juniper.huddle.setName("Juniper Vale"))
        assertTrue(wren.huddle.sync())
        assertEquals(Messages.LEVEL, wren.state.now.friends.single().level)
        assertTrue(juniper.huddle.sync())
        assertArrayEquals(mine.jpeg, juniper.photos.shown.value[wrenOnJuniper.id]?.jpeg)
    }

    @Test
    fun `a photo whose profile could not be written stays as it was, so friends and this phone agree`() = runTest {
        val wren = phone("Wren")
        val juniper = phone("Juniper")
        friends(wren, juniper)
        val first = photo(1)
        assertTrue(wren.huddle.setPhoto(first))
        wren.state.writable = false
        assertFalse(wren.huddle.setPhoto(photo(2)))
        assertArrayEquals(first.jpeg, wren.photos.shown.value[HuddlePhotos.OWN]?.jpeg)
        assertArrayEquals(first.jpeg, tempPhotos(wren.dir).load()[HuddlePhotos.OWN]?.jpeg)
    }

    @Test
    fun `a friend's photo this phone could not write is read again at the next sync, and after 3 such reads their profile reads without it (cf2)`() = runTest {
        val wren = phone("Wren")
        val juniper = phone("Juniper")
        val (_, wrenOnJuniper) = friends(wren, juniper)
        assertTrue(juniper.huddle.sync())
        val mine = photo(1)
        assertTrue(wren.huddle.setPhoto(mine))
        assertTrue(juniper.dir.setWritable(false))
        assertTrue(juniper.huddle.sync())
        assertNull(juniper.photos.shown.value[wrenOnJuniper.id])
        assertEquals("not acknowledged", 1, server.waiting(wrenOnJuniper.inBox).size)
        assertTrue(juniper.dir.setWritable(true))
        assertTrue(juniper.huddle.sync())
        assertArrayEquals(mine.jpeg, juniper.photos.shown.value[wrenOnJuniper.id]?.jpeg)
        assertTrue(server.waiting(wrenOnJuniper.inBox).isEmpty())
        // A phone that never can: read again 3 times, then the profile (a new name) reads without the photo, and is let go.
        assertTrue(juniper.dir.setWritable(false))
        assertTrue(wren.huddle.setPhoto(photo(2)))
        assertTrue(wren.huddle.setName("Wren Vale"))
        repeat(Huddle.NOT_OPENED_RETRIES) { assertTrue(juniper.huddle.sync()) }
        assertEquals("Wren", juniper.state.now.friends.single().name)
        assertTrue(juniper.huddle.sync())
        assertEquals("Wren Vale", juniper.state.now.friends.single().name)
        assertArrayEquals("the photo before stays", mine.jpeg, juniper.photos.shown.value[wrenOnJuniper.id]?.jpeg)
        assertTrue(server.waiting(wrenOnJuniper.inBox).isEmpty())
        assertEquals(0, juniper.state.now.friends.single().notOpenedReads)
        assertTrue(juniper.dir.setWritable(true))
    }

    @Test
    fun `a friend's photo that does not open as a picture is ignored, and their face keeps its letter`() = runTest {
        val wren = phone("Wren")
        val juniper = phone("Juniper")
        val (_, wrenOnJuniper) = friends(wren, juniper)
        assertTrue(wren.huddle.setPhoto(NowCover(Random(5).nextBytes(2_000))))
        assertTrue(juniper.huddle.sync())
        assertNull(juniper.photos.shown.value[wrenOnJuniper.id])
        assertTrue(tempPhotos(juniper.dir).load().isEmpty())
        assertEquals("the profile itself still reads", "Wren", juniper.state.now.friends.single().name)
    }

    @Test
    fun `removing a friend lets their photo go, and so does their goodbye on the other phone`() = runTest {
        val wren = phone("Wren")
        val juniper = phone("Juniper")
        val (juniperOnWren, wrenOnJuniper) = friends(wren, juniper)
        assertTrue(wren.huddle.setPhoto(photo(1)))
        assertTrue(juniper.huddle.setPhoto(photo(2)))
        assertTrue(juniper.huddle.sync())
        assertTrue(wren.huddle.sync())
        assertTrue(juniperOnWren.id in wren.photos.shown.value)
        assertTrue(wrenOnJuniper.id in juniper.photos.shown.value)
        assertTrue(wren.huddle.remove(juniperOnWren.id))
        assertEquals(setOf(HuddlePhotos.OWN), wren.photos.shown.value.keys)
        assertEquals(setOf(HuddlePhotos.OWN), tempPhotos(wren.dir).load().keys)
        assertTrue(juniper.huddle.sync())
        assertTrue(juniper.state.now.friends.isEmpty())
        assertEquals("your own stays", setOf(HuddlePhotos.OWN), juniper.photos.shown.value.keys)
        assertEquals(setOf(HuddlePhotos.OWN), tempPhotos(juniper.dir).load().keys)
    }

    @Test
    fun `a backup carries your photo and your friends', and a restore brings them back, keeping a photo the new phone has`() = runTest {
        val wren = phone("Wren")
        val juniper = phone("Juniper")
        val (juniperOnWren, _) = friends(wren, juniper)
        val mine = photo(1)
        val theirs = photo(2)
        assertTrue(wren.huddle.setPhoto(mine))
        assertTrue(juniper.huddle.setPhoto(theirs))
        assertTrue(wren.huddle.sync())
        val section = wren.huddle.backupSection()!!
        val opened = HuddleBackup.open(section, CharArray(0))!!
        assertEquals(setOf(HuddlePhotos.OWN, juniperOnWren.id), opened.photos.keys)

        val newPhone = phone(null)
        assertEquals(1, newPhone.huddle.restore(section, CharArray(0)))
        assertArrayEquals(mine.jpeg, newPhone.photos.shown.value[HuddlePhotos.OWN]?.jpeg)
        assertArrayEquals(theirs.jpeg, newPhone.photos.shown.value[juniperOnWren.id]?.jpeg)
        assertArrayEquals(theirs.jpeg, tempPhotos(newPhone.dir).load()[juniperOnWren.id]?.jpeg)

        // A phone with a photo of its own keeps it, as it keeps its own name.
        val other = phone("Rook")
        val rooks = photo(4)
        assertTrue(other.huddle.setPhoto(rooks))
        assertEquals(1, other.huddle.restore(section, CharArray(0)))
        assertArrayEquals(rooks.jpeg, other.photos.shown.value[HuddlePhotos.OWN]?.jpeg)
        assertArrayEquals(theirs.jpeg, other.photos.shown.value[juniperOnWren.id]?.jpeg)
        assertEquals("Rook", other.state.now.name)
    }

    @Test
    fun `the store keeps each photo as a file, reads them back once, and lets go of those of friends no longer here, never yours`() = runTest {
        val dir = folder.newFolder()
        val store = tempPhotos(dir)
        assertTrue(store.load().isEmpty())
        assertTrue(store.put(HuddlePhotos.OWN, photo(1)))
        assertTrue(store.put("f-kit", photo(2)))
        assertTrue(store.put("f-wren", photo(3)))
        assertEquals(setOf(HuddlePhotos.OWN, "f-kit", "f-wren"), tempPhotos(dir).load().keys)
        store.keep(setOf("f-kit"))
        assertEquals(setOf(HuddlePhotos.OWN, "f-kit"), store.shown.value.keys)
        assertEquals(setOf(HuddlePhotos.OWN, "f-kit"), tempPhotos(dir).load().keys)
        assertTrue(store.put("f-kit", null))
        assertEquals(setOf(HuddlePhotos.OWN), tempPhotos(dir).load().keys)
        // A file that is not a photo of its own (a half-written one) is not read as one.
        File(dir, "f-rook.jpg.part").writeBytes(photo(4).jpeg)
        assertEquals(setOf(HuddlePhotos.OWN), tempPhotos(dir).load().keys)
    }

    @Test
    fun `the photo made from the circle's square is 128 px within the cap, at the best quality that fits`() {
        for (px in listOf(300, 1_000)) {
            val bytes = picture(px, quality = 95)
            val square = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            val made = HuddleGraph.photoOf(square)!!
            assertTrue("${made.jpeg.size} bytes", made.jpeg.size in 1..Messages.PHOTO_MAX_BYTES)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(made.jpeg, 0, made.jpeg.size, bounds)
            assertEquals(Messages.PHOTO_PX, bounds.outWidth)
            assertEquals(Messages.PHOTO_PX, bounds.outHeight)
            assertTrue(made.picture != null)
        }
    }
}
