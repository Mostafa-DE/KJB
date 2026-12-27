package app.lyrify.huddle

import app.lyrify.SecureRandom
import app.lyrify.backup.ZipLimits
import kotlinx.coroutines.runBlocking
import okio.Buffer
import okio.GzipSink
import okio.buffer
import okio.use
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTimedValue

/**
 * The backup's Huddle section as KJB writes it before its gzip moves to Okio (T-A6-4): sections today's writer made,
 * plain and sealed, each with a card line past 8 KiB, read back whole; a format 1 section; the two limit tests of
 * HuddleStoreTest, here over a history kept in memory; and bytes after the gzip end, which Okio refuses.
 */
class HuddleBackupTest {
    private val lantern = CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 201_000)
    private val bell = CardSong("Brass Bell", "Kit Calloway", "Harbour Glass", 187_500)

    private val random = SecureRandom()
    private val card = Card(CardKind.SONG, listOf(lantern), note = "for the drive")

    private fun friend(id: String, name: String = "Juniper") = Friend(
        id = id,
        name = name,
        outBox = "out-$id",
        inBox = "in-$id",
        outKey = "ok-$id",
        inKey = "ik-$id",
        joinId = "join-$id",
        addedAt = 1_000,
        rename = "Junco",
        sharePlays = true,
        lastSentAt = 2_000,
        seen = listOf("m1", "m2"),
    )

    private val full = HuddleState(
        name = "Wren",
        friends = listOf(friend("f1"), friend("f2", "Rook")),
        invites = listOf(PendingInvite("pub", "private-key-1", "tok", "owner-id-1", 3_000, card)),
        inbox = listOf(Received("m9", "f1", 4_000, card, opened = true)),
        plays = listOf(FriendPlay("f2", 5_000, bell)),
        outbox = listOf(Outgoing("m10", "out-f1", "data", Kind.PLAY, 6_000, 6_500)),
        privateUntil = HuddleState.FOREVER,
        backupKey = BackupKey("salt", 1_000, "key"),
        past = listOf(PastFriend("f3", "Kea", 7_000)),
    )

    private val cards = listOf(
        Received("m9", "f1", 4_000, card, opened = true),
        Sent("m10", "f1", 4_500, Card(CardKind.PLAYLIST, listOf(lantern, bell), name = "Sunday drive", note = "for the coast")),
        Sent("m11", "f2", 3_000, card, delivered = false),
    )
    private val plays = listOf(FriendPlay("f2", 5_000, bell, favourite = true), FriendPlay("f1", 4_800, lantern), FriendPlay("f2", 2_000, lantern.copy(artist = null)))

    private suspend fun history(cards: List<KeptCard> = emptyList(), plays: List<FriendPlay> = emptyList()): HuddleLog =
        MemoryHuddleLog().also { assertTrue(it.keep(cards, plays, playsFrom = 0)) }

    /** The history in a list: [seal] reads only [cards] and [plays], in pages. */
    internal class MemoryHuddleLog : HuddleLog {
        private val kept = ArrayList<KeptCard>()
        private val played = ArrayList<FriendPlay>()

        override suspend fun keep(cards: List<KeptCard>, plays: List<FriendPlay>, playsFrom: Long, camps: List<CampRecap>): Boolean {
            kept += cards
            played += plays
            return true
        }

        override suspend fun cards(from: Int, limit: Int): List<KeptCard> = kept.sortedByDescending { it.at }.drop(from).take(limit)

        override suspend fun plays(friend: String?, from: Int, limit: Int): List<FriendPlay> =
            played.filter { friend == null || it.friend == friend }.sortedByDescending { it.at }.drop(from).take(limit)

        override suspend fun card(id: String): KeptCard? = error("not read by seal")
        override suspend fun thread(friend: String, from: Int, limit: Int): List<KeptCard>? = error("not read by seal")
        override suspend fun received(from: Int, limit: Int): List<Received>? = error("not read by seal")
        override suspend fun received(friend: String, from: Int, limit: Int): List<Received>? = error("not read by seal")
        override suspend fun playsSince(from: Long): List<FriendPlay>? = error("not read by seal")
        override suspend fun opened(id: String, dismissed: Boolean): Boolean = error("not read by seal")
        override suspend fun opened(ids: List<String>): Boolean = error("not read by seal")
        override suspend fun unplayed(): List<Received>? = error("not read by seal")
        override suspend fun cardsPlayed(ids: List<String>): Boolean = error("not read by seal")
        override suspend fun forget(friend: String): Boolean = error("not read by seal")
    }

    /** [NewestCamps] given [camps], each with its size, and the most it held at any time. */
    private fun newestOf(camps: List<Pair<CampRecap, Int>>): Pair<NewestCamps, Int> {
        val newest = NewestCamps()
        val (most, took) = measureTimedValue { camps.maxOf { (camp, bytes) -> newest.add(camp, bytes).let { newest.held.size } }.also { newest.cut() } }
        assertTrue(took < 60.seconds, "$took")
        return newest to most
    }

    private fun camp(n: Int) = CampRecap("c-$n", 1_000_000L - n, 1_000_000L - n, hosted = false)

    @Test
    fun `however many Camps a backup has no more than twice those that come back are held while it is read`() {
        val all = (1..50_000).map { camp(it) to 80 }
        for ((order, camps) in mapOf("newest first" to all, "oldest first" to all.reversed(), "no order" to all.shuffled(Random(7)))) {
            val (newest, most) = newestOf(camps)
            assertEquals(all.take(HuddleBackup.CAMPS_MAX), newest.held, order)
            assertEquals(45_000, newest.leftOut, order)
            assertTrue(most <= 2 * HuddleBackup.CAMPS_MAX, "$order: $most held")
        }
    }

    @Test
    fun `nor more than twice their bytes`() {
        val all = (1..500).map { camp(it) to CampRecap.BYTES_MAX }
        for ((order, camps) in mapOf("newest first" to all, "oldest first" to all.reversed(), "no order" to all.shuffled(Random(7)))) {
            val (newest, most) = newestOf(camps)
            assertEquals(all.take(16), newest.held, order)
            assertEquals(484, newest.leftOut, order)
            assertTrue(most <= 32, "$order: $most held")
        }
    }

    @Test
    fun `an older Camp never takes the room of a newer one that was left out`() {
        val large = (1..40).map { camp(it) to CampRecap.BYTES_MAX - 1 }
        val (newest, _) = newestOf(large + (camp(99) to 9))
        assertEquals(large.take(16), newest.held)
        assertEquals(25, newest.leftOut)
        val (again, _) = newestOf(large + List(20) { large.first() } + (camp(99) to 9))
        assertEquals(large.take(16), again.held, "the same Camp many times")
        assertEquals(25, again.leftOut, "the same Camp many times")
        val mixed = (1..3_000).map { n -> camp(n) to Random(n).nextInt(1, CampRecap.BYTES_MAX) }
        var room = HuddleBackup.CAMPS_BYTES
        val first = mixed.takeWhile { (_, bytes) -> (room >= bytes).also { room -= bytes } }
        repeat(20) { seed ->
            val (any, _) = newestOf(mixed.shuffled(Random(seed)))
            assertEquals(first, any.held)
            assertEquals(mixed.size - first.size, any.leftOut)
        }
    }

    @Test
    fun `a Camp left out is counted once however often it comes again and one that comes back never`() {
        val all = (1..12_000).map { camp(it) to 80 }
        val (newest, _) = newestOf(all + List(50) { all.last() } + List(50) { camp(1).copy(startedAt = 5) to 80 })
        assertEquals(all.take(HuddleBackup.CAMPS_MAX), newest.held)
        assertEquals(7_000, newest.leftOut)
    }

    @Test
    fun `the ids of only 10000 Camps left out are held and past them one that comes again is counted again`() {
        val all = (1..20_000).map { camp(it) to 80 }
        assertEquals(15_000, newestOf(all).first.leftOut)
        assertEquals(20_000, newestOf(all + all).first.leftOut)
    }

    @Test
    fun `a Camp of any shape is within its bytes as JSON and one more of its songs is not when they were cut by size`() {
        val random = Random(7)
        val letters = listOf("a", "é", "語", "🤘", "\"", "\\", "\n", "\u0001", " ")
        fun text(least: Int, most: Int = Messages.TEXT_MAX) = clip((letters.random(random) + letters.random(random)).repeat(100), random.nextInt(least, most) + 1).orEmpty()
        fun bytes(camp: CampRecap) = HuddleJson.json.encodeToString(CampRecap.serializer(), camp).encodeToByteArray().size
        var cut = 0
        repeat(300) { n ->
            // Every second one is large, so that many are cut.
            val large = n % 2 == 0
            val least = random.nextInt(if (large) 150 else 0, 190)
            val hashes = List(random.nextInt(1, 1_200)) { if (it == 0) "" else "$it${text(0, 20)}" }
            val songs = List(random.nextInt(if (large) 800 else 0, 1_100)) { RecapSong(hashes.random(random), CardSong(text(least), text(least).takeIf { random.nextBoolean() }, text(least).takeIf { random.nextInt(9) > 0 }, random.nextLong()), random.nextLong(), random.nextLong()) }
            val given = camp(n).copy(songs = songs, loved = (hashes.shuffled(random).take(random.nextInt(0, hashes.size + 1)) + "of no song").associateWith { random.nextInt() }, goodbyes = List(random.nextInt(0, 9)) { RecapGoodbye(text(0), "rock") }, closing = text(0))
            val back = assertNotNull(given.withinLimits(), "$n")
            assertTrue(bytes(back) <= CampRecap.BYTES_MAX, "$n: ${bytes(back)}")
            assertEquals(songs.take(back.songs.size).map { it.hash to it.song.title }, back.songs.map { it.hash to it.song.title }, "$n")
            val kept = back.songs.mapTo(HashSet()) { it.hash }
            assertEquals(given.loved.keys.filter { it in kept }, back.loved.keys.toList(), "$n")
            if (back.songs.size == minOf(songs.size, CampRecap.LIST_MAX)) return@repeat
            cut++
            val next = songs[back.songs.size]
            fun within(value: Long, most: Long) = value.coerceIn(0, most)
            val one = next.copy(song = next.song.copy(durationMs = within(next.song.durationMs, CampRecap.MS_MAX)), at = within(next.at, CampRecap.TIME_MAX), heardMs = within(next.heardMs, CampRecap.MS_MAX))
            val more = back.copy(songs = back.songs + one, loved = back.loved + listOfNotNull(given.loved[next.hash]?.let { next.hash to it.coerceIn(0, CampRecap.COUNT_MAX) }))
            assertTrue(bytes(more) > CampRecap.BYTES_MAX, "$n: ${bytes(more)} with one more")
        }
        assertTrue(cut in 50..250, "$cut cut by size")
    }

    @Test
    fun `half an emoji in a Camp's text is past its limits and a whole one is not`() {
        for (half in listOf("\ud83e", "a\udd18", "\udd18\ud83e", "\ud83e\ud83e\udd18")) assertNull(camp(1).copy(closing = half).withinLimits())
        val whole = camp(1).copy(closing = "\ud83e\udd18\ud83e\udd18 \ufffd ?")
        assertEquals(whole, whole.withinLimits())
    }

    /** A playlist whose one line in the section runs past 8 KiB, past an Okio segment. */
    private val long = Sent(
        "m12", "f2", 4_200,
        Card(CardKind.PLAYLIST, (1..100).map { n -> CardSong("Song $n of the long coast road, every tag long as tags get", "Kit Calloway and the Harbour Glass Choir", "Harbour Glass (deluxe edition)", 200_000L + n) }, name = "The whole coast", note = "for the long drive"),
    )
    private val photo = NowCover(ByteArray(64) { (it * 7).toByte() })

    /** What a section holds back: the state without what was waiting to go, every card the newest first, every play. */
    private fun assertWhole(back: HuddleBackup.Opened?, backupKey: BackupKey?) {
        assertNotNull(back)
        assertEquals(full.copy(inbox = emptyList(), outbox = emptyList(), backupKey = backupKey), back.state)
        assertEquals((cards + long).sortedByDescending { it.at }, back.cards)
        assertEquals(plays, back.plays)
        assertEquals(setOf("f1"), back.photos.keys)
        assertContentEquals(photo.jpeg, back.photos.getValue("f1").jpeg)
    }

    @Test
    fun `a plain section today's KJB wrote one card line past 8 KiB reads back whole`() {
        val section = """{"format":2,"lines":"H4sIAAAAAAAA_9XcW2_bNhQH8Pd9CkFPG-AAJimKUt6Sou0ap0mW9LI1KAbGomPGsuTqktQr-t1HSrGd5KgDhqLD_nmJRN0Ojw79Q5vkfAnr6dws9TtT1bYswn0-Cgu9NOF--L4yRTgKZ5U1RVaH-5dfQpu58RkLt-cctYVdmcoNlG1zWH52Q25jrzvFFv2ALfp9d2Bi1v6MxeaEft_e79-Utnjln-A3-iGdZSY7aMJ9Nh6PR6GLaPvcaemO13NdmbNcr118TdWaUZjrurkwReMv4t1FtXHz2L8Ml_6GSx5-HIWNXvixos1z94x6UZ-Yu5PuzjOd1-4uRdmcrkxhsnOj_dy72-SzzSWrtp5vtnNza3IXYP9oH4vJ-mNfR5uM8V3GzstyQdLFn6SLP00Xf5IuTtPF4dP10c_x1jamL7ZVe5XbaT9nt-2iWVX2Vjfmfqjf2VuY9Z4PtSm7IP13n727wpXlfv99z2bdKUudGT9R0U10qiv35C_hwhY-ixenJy99isriun9-Y5vcJ-9MuwoPjnXRmMovCF01tnZ3CSe2CZ7pPC_v9NqP51ft0g3_qqursq2Cl26CtRvP2ko3bm29rn2K_ZvxM-3fTJ8Tlz7_oFlZBc3cBJmbmfErz-ZmU0lhbovF40xd-XK5dJur_oW6kPu1uqk47YKU_Tt1k_JT3UzpsHKhBYcmz79zPixR7gkuvJm-defYZlMTPkRXwdsYfY3W9-H2L-5t0VhXCCnnQig-FnEiI6VkMlaj8EpPF-2qe899hvzlfvbd9dpHu_00Eru1NTE69BU268pZ3Wf6YSXuqu9hTWZVuVpZn6LLj19_cpU3L5vS52v3eXezMu5weHAwPX1xfnczuXkenY0_nLx70Vj9-6GYle9fL-Sn-afJHr-dvjkeN8W13FPsz4PXk-fn17MjOx6fjo-O3r7IzIf3n_8y5ctXN1Jnq0m7bn8Lv_qn1m4Zbh-6ZOPtZ-8mBv8-IzlQumfHB38cv7p481-V7-jHVdJ2ZYQXbZHp9XYxPFkj09JXwZM1kpncnVz5QvGfbkNZ5Y-yulklEf-3Wb1wIwELylkXTe73upCCqtTZKHBlVq2DRl_3h3Ttt-vg2jTfSlOgi6y716MkBc_mpa2-lcLgZzfj9rMJTGZ9Hn8hr8t9sYevqwubI4TNSdgCIWxBwo4Qwo5I2BIhbEnCjhHCjknYCiFsRcJOEMJOSNgpQtgpCZuNAeJmYxo3gpOMOskQoGQUSoYgJaNSMgQqGaWSIVjJqJUMAUtGsWQIWjKqJUPgklEuGYKXjHrJEbzk1EuO4CUf-HclgpeceskRvOTUS47gJadecgQvOfWSI3jJqZccwUtOveQIXnLqJUfwklMvBYKXgnopELwU1EuB4KUY-I9YBC8F9VIgeCmolwLBS0G9FAheCuqlQPBSUC8FgpeCeikQvBTUywjBy4h6GSF4GVEvIwQvI-plhOBlNPCTSwQvI-plhOBlRL2MELyMqJcRgpcR9TJC8DKiXkYIXkbUS4ngpaReSgQvJfVSIngpqZcSwUtJvZQIXsqBX_VB8FJSLyWCl5J6KRG8lNRLieClpF5KBC8l9TJG8DKmXsYIXsbUyxjBy5h6GSN4GVMvYwQvY-pljOBlPPC7sQhextTLGMHLmHoZI3gZUy9jBC9j6qVC8FJRLxWCl4p6qRC8VNRLheClol4qBC8V9VIheKmolwrBSzXwxyQIXirqpULwUlEvFYKXinqZIHiZUC8TBC8T6mWC4GVCvUwQvEyolwmClwn1MkHwMqFeJgheJtTLBMHLZOCvLxG8TKiXCYKXCfUyRfAypV6mCF6m1MsUwcuUepkieJlSL1MEL1PqZYrgZUq9TBG8TKmXKYKXKfUyRfAyHWhXgOBlOtSvAABM9qjp0Bt3_7t5me8aDD3pO9RFO9iga6j5UGWmxg1muwZEaTjY1QmwIVnZNXzb9JHLbL20de0H-v5fA72XWDjUewmxGduDd72brW_D5qfwv2jCti1BGtW26JKhqH5EuzDaHe6f88UH8_WtyO7bEn5nPH8DF3tmSwlTAAA"}"""
        assertWhole(HuddleBackup.open(section, CharArray(0)), backupKey = null)
    }

    @Test
    fun `a sealed section today's KJB wrote reads back whole with its passphrase and with no other`() {
        val section = """{"format":2,"kdf":"pbkdf2-sha256","rounds":1000,"salt":"Aj-d6AMAG-2lHKT_RHqhDw","box":"ARgUIbFbQijbd9yEGIP80kv9Qwc_hW0GjxQs45sN4sfSu1D_Wb16M3mY6beOd28hsHRFfimF8pkZtIsrpjt1CYIo8FAaZfgJOkEyh4EsOXk7vpvk5DRs2J0EuP-V58MpqukAHjupBajLKf-fhwlLmyUNQdCJDI9LBqGWG2r5LiH8mMOsc2VSIbj3JLpy8zb_i4UxvgYok8zRwAjlzGteHraUjwGqFXsxczJ-J_k-yK2zWJKoJeD6rbUWYKhP83m6E28LF0jilcfy51beeuiCQuk0JO7X2Llq4wFNJfvaEUe_uxsHffPPqDgnUMavHLevOjkooAD3Z5Dx7lhaXr6UICUjmSvYBhZFW9qrYlVuW2VciSqVBpDwatLJM64kur2uIPtrStGhCOBSTQvyMXKb2c0SwC8wp112U0fW5Jl6NKULKCWV6Ue9XeetHa-Lbk3B53bOxfHOYTkYfNXtdn-zK9vKkjT_P_nppZGctvWTttjVP5ZmJVsXfu1eVVF9qUsvOnzYr-kABz7rd2ASUnnzFY2wfk9_unKIJIFGXgko3im86_czFHmYLbFB5IfIrTYlYvvtFNt-dilWqYe5gXKQUczk_uL67t62l9CeC7K3u-k3TugCYsjWm0h2G1ceftZPvmSh87cnDZ885E5fUpDsrWSth9RHWCztUUTR2gduDb4TN9NCxiVN3c9XIIuJNjbu9NIIeTQfke0dy0wlXB43EX6toU5geKnFZWa8H-wjQ7WrZf0zqkiJF7U1JSoHnX8MpHQGtYfTYNI-_Tb0O7GMwH6Kv7edeFiSzioFAVijdAicEH-ytRNPAzgWg6hCrCxCP1qarfJRCJS08H0jl0faI81UGDF77ZLPOzflEVLvGvTI-Ulhn3GQrF1HOQpBSSCusLHGNRHbj-fXksGmdwN1mLiegdmHZcGydqSw1OTuxFBHuBjPpKdPG3PPL9XoIjA__KjdWxpJe3HO2u2uABWlgD2kU2eTT813lqBsKX29n_6bbIoW098KqGSB8X8cf8pj3jp3OusdWTYx1iyc9eAqvsW8JolWJftrg5i6Cz4yP5Sc4nJvtyKR4IIOs0u8c55ROQdj9X8Q2OLJDsoQDddPM_VKIc9-KMM_m8kolubDMSEYuNS1995J4bvHCmtZVVUu8Yg2rvRHeZPp0u9OxDr7VIHvBV7NHx9vpcBzS3EOipMsR86aCbtfn9Gp3CxFJgoAHzJ6mO-Wxkoa0CzPk2mUqfJIn1c5IpR-6iLHPFAQOEXuJknGO9L2oLc2Wnrr3vuahqnY3G3sjMd31aEsCvKNIUCm7rPKtsd0ZEFHTupPHXd6JTitdsPwC4bmomg-PuBEIgmh0B4qUS86qbdaNK6W1lMz0YWSMWY0KRWvO0S_AD7wJSPQVI0voitYT8d6_KslWVNkGoCraz0lz6QO_ukg_15D4xSfUBXfs-d-v-uAIDF7o9y-SVrWwN-8fLt_cyjkNEtcn0Tuev6n3v5VJuWW1p6IKT69FsoP_wTbJ8IvZB9kZjoe0_ipqueU2TPUC9n90fPPBt-fxVwJH-5hvic5OQIe4Zw92VjiawwmrBnbNc2Pem369jLyXLZvS_mf02D1-79oJQ12db15PC6esS2fR3WQjD3FzMLGKv13iJkUOEOzrxmGihfeX-ERXwFb9yi7zWC-Pe79WgtaR21gDk9PNiagBQlmr7ZonDkWi71y0LnF72vybm2GlxNlSKSU9vij2fgzAF5POGU_S2aJbmazs9CIGCLdkgEoCXeX2qR3MPADHvJR5FXC8sLxWUJT8RD0v7u6hRNUDGESKk9vpWHYmUj49Y-lwjmJZLTbu5xf6tggWqzUX0gwQMkb5EsvNcMgL3jmtBQRZez3U8xROvjI3DGmq0sqHV7EcGrF8I86TxcY3MGFpsJEai3jftcnAENII94nwrzhpAFi_VkV7MtIwom76vCkBiCBaavi8XneK0T1ZSHi-xwWL5sV_a4JbRzwWZAkau3lelFfb5W46Su-TiSuXiUJlG-uus6VKCLP3zZjv40c8qgVXod6k-KKcB_lYQ1LrYgZFhYP7qcPAnM24i8Wfnyg1KKaxJk9KTAFRtpcuU4P1I69mg"}"""
        assertWhole(HuddleBackup.open(section, "correct horse".toCharArray()), BackupKey("Aj-d6AMAG-2lHKT_RHqhDw", 1_000, "SG7BbvLGaa3qB1JuTfz3j2skkbbpKKjZXGjRYx2IKTc"))
        assertNull(HuddleBackup.open(section, "correct horses".toCharArray()))
    }

    /** T-I2-3: the two sections the iPhone wrote, from the `T-I2-3` lines of iOS CI's log (run 50508702029), read as the two above. */
    @Test
    fun `a section the iPhone wrote reads back whole on the JVM plain and sealed`() {
        val plain = """{"format":2,"lines":"H4sIAAAAAAAAANXcW2_bNhQH8Pd9CkFPG-AAJimKUt6Sou0Sp0mW9LK1KAbGomPGsuTqksQr-t1HSrGd5qgDhqLD_nmJRF14eHjoH9ok_BzW07lZ6remqm1ZhPt8FBZ6acL98F1linAUzipriqwO9z98Dm3m2mcs3N5z3BZ2ZSrXULbNYXnvmtzBXneLLfoGW_Tn7sLErP0di80N_bl9OL8pbXHke_AHfZPOMpMdNOE-G4_Ho9BFtO13Wrrr9VxX5jzXaxdfU7VmFOa6bi5N0fiHePdQbdw49j-ES__CJQ8_jsJGL3xb0ea566Ne1Kfm7rR780zntXtLUTZnK1OY7MJoP_buNfls88iqreeb49zcmtwF2HftYzFZf-3LaJMxvsvYRVkuSLr4k3Txp-niT9LFabo4fLo--jHe2sb0xbZqr3I77cfsjl00q8re6sY8NPUnewuz3vOhNmUXpP_us3dXuLLc77_v2ay7Zakz4wcquoFOdeV6_hwubOGzeHl2-tKnqCyu-_4b2-Q-eefaVXhwoovGVH5B6KqxtXtLOLFN8EzneXmn1749v2qXrvlXXV2VbRW8dAOsXXvWVrpxa-tV7VPsZ8aPtJ-ZPicufb6jWVkFzdwEmRuZ8SvP5mZTSWFui8UmUyN_6-WjBE_1cnW0veiWq7-zm5s-qVe-sj64w1U_9250_bLeFKd245H99Lvx-6xsRn9YuVEEhybPv3PoLFGuBzeSmb5199jGPArRFfs2Rl_O9UO4_Ry_KRrraiblXAjFxyJOZKSUTMZqFF7p6aJddSXRj94_7offPa99tNsPLrFbhhOjQ1-Ms67y1cOkPC7aXaE-Lt-sKlcr61Pk31837qzv7MtPrmLnZVP65O0-J29Wxt0bHhxMz15c3N1Mbp5H5-P3p29fNFb_fihm5btXC_lp_mmyx2-nr0_GTXEt9xT78-DV5PnF9ezYjsdn4-PjNy8y8_7d_V-mfHl0I3W2mrTr9rfwi--1dst32-mSjbef2ZsY_ORGcqDkz08O_jg5unz9X5X96MeV1XZFhZdtken1dhE9WVvT0pfEk7WVmdzdXPmJ9J-KQ1nlX2V1s2Qi_m-zeulaAhaUsy6a3J91IQVVqbNR4GquWgeNvu4v6dof18G1ab6VpkAXWfeur5IUPJuXtvpWCoOf3YjbexOYzPo8_kKmy32xx9PVhc0RwuYkbIEQtiBhRwhhRyRsiRC2JGHHCGHHJGyFELYiYScIYSck7BQh7JSEzcYAcbMxjRvBSUadZAhQMgolQ5CSUSkZApWMUskQrGTUSoaAJaNYMgQtGdWSIXDJKJcMwUtGveQIXnLqJUfwkg_8uxLBS0695AhecuolR_CSUy85gpeceskRvOTUS47gJadecgQvOfWSI3jJqZcCwUtBvRQIXgrqpUDwUgz8RyyCl4J6KRC8FNRLgeCloF4KBC8F9VIgeCmolwLBS0G9FAheCuplhOBlRL2MELyMqJcRgpcR9TJC8DIa-MklgpcR9TJC8DKiXkYIXkbUywjBy4h6GSF4GVEvIwQvI-qlRPBSUi8lgpeSeikRvJTUS4ngpaReSgQv5cCv-iB4KamXEsFLSb2UCF5K6qVE8FJSLyWCl5J6GSN4GVMvYwQvY-pljOBlTL2MEbyMqZcxgpcx9TJG8DIe-N1YBC9j6mWM4GVMvYwRvIyplzGClzH1UiF4qaiXCsFLRb1UCF4q6qVC8FJRLxWCl4p6qRC8VNRLheClGvhjEgQvFfVSIXipqJcKwUtFvUwQvEyolwmClwn1MkHwMqFeJgheJtTLBMHLhHqZIHiZUC8TBC8T6mWC4GUy8NeXCF4m1MsEwcuEepkieJlSL1MEL1PqZYrgZUq9TBG8TKmXKYKXKfUyRfAypV6mCF6m1MsUwcuUepkieJkObFeA4GU6tF8BAJjsq02HXrv3383LfLfB0JN9h7poBzf2Gtp8qDJT4xqz3QZEaTi4qxPgRmZlt1HcZv-5zNZLW9e7_coG9l5i4dDeS4ibuD2a691o_Z5sfgj_ix3ZtiVIo9oWXTIU1Y_YLoxuFffP-eKD-fpWZA_bGX5nPH8D9tJSokFTAAA"}"""
        val sealed = """{"format":2,"kdf":"pbkdf2-sha256","rounds":1000,"salt":"al-KtvDsz6GXtWSXKFMwFg","box":"AUfwfXaxng11lXRx1uff_V-naR8JVrTLs_OsY9RxCPXFlkXoUvbJ9qfSArPyl4wxas2Vg2PoDDMbLSMKn75JGCnuB9Es_gn3XQPafexHsJ4Gl7J7iAGXFpYOQ7hFhUSCrM35X45xL2IFeDCEhjxsuuKIqf-jFGv1IIsxsGRWTjI4cetBm260lMrhKwTpcxkBk36BxEH2lbrnyGap_M9IqDXQb-Fd1gt3sdZnJsVNzTMJcV31tirHoCUpR4o9ssrjqJ20LedM6-QGPKMMRXJ9nAl3Ahw_fUQCQx2VgsgoDHe8aerc4pz_0cwdrSN2k6sh5YPyVVuTWEWr6H6i3Ojzqnso1oCn6e0LrfAXXu5cwwDHgKfU8CZmdOkudG4_JfKyd-Ba4yutL3xKvcMZGXoOljlAPmgnN1I17SnL_9wNrYBR495Amf3ViZ-8buJEzJwdMtgtFyZkOHLucUYmcFacQ2cjDx05Jq5_eikZNBm4UwErVIVisRgfT1SA2gzxFuAGFtsb1fJSfSx2t-oq0cw4leYBiIKeziZtpBxM7Ewtw15XbkgKZCcD0Mz-SDcGMQQlnDwLXwhelzp5avaJotaqD_BvHuwRagPnTZ31Loq2O8W-oVI0NatPQDL5w_NKy4ggg39uEG1OeMkfAsE1NWlPExJEqm91QTaJDdEavYAtckF6VWD9QNLkfZ1kxN5xz329-jkKKh074xkyTdCmVGeOLT9n2jeP-_edxwRJOufzRk1evhh_n86cuMPlJ7x8npz6FHlP5Hprju9GMJPDO8CRROhLxc8pw5wRQfJ3Ssb2_R_bbONnRuMc2YXUlJip9KrZwQWgPCL4wkMBM8qJYLB4Qu2XHjgVyJTiDa4iQ9w-1OzFKd2H59FND4-mpJ7WioHoKVanrzG-XSjCIQEzpY0BQELk9YlnAR4u9h3uxXc2s9hs2JUMv068gY1vmfzQCDhzzuFPy0i6Pto8eArGn_hIP0ajLAdlfYKMrIhPlzo3WfAUL0wF_WW_JxaZgGAwTamt56JUBoJfzs9rV3inWZhlk4Y97pmoyx5H-2-C9dSFeiuDM7-xDG_V-Nm2gW_6gdWli3gc5TnllkivQjtjVTRtxSbai54qsm_u2dZ4HQswTF95n7VVn6_iAe4XEapAz_tkLZfvBVCRzVJWJW34Q7Eea5D9tACXtR7c4eSRkCP6-Pfry4WZ44jJS7p_J3vOvbsYMv9c6gSUlJr2jthKUrnH-3SLLFF8hs6NZEFucK-AL8z8etwWctCiwbRKGqcaFRcE_eBw9F6rcOxCKPJLjrb4tEDgIFAOTnx7_hSN9o54sjCF8C9B1pAd4G88197uAiBdNUWiUcNOnyCjZlL5vXmD1SlfrkG91p6A-1hjYQnc4Uv6M1nK6Xuyo6-oWYbswMk5SkiERadIaaX1TNrvM10buANw4weuFYV75kaGvHfr1EN-Hyj5xmFpD_iOhJwEZuBUHLzOp4V6AqVBrng0HiUuhc88L-JCdUFAnw3rFu3FB068P9rV-hDrn7y4BG_tcEyd7Lzq8955pLbAnx5QCb4pcnCmG0GlcII_m-TVLT4Mb7rSPoLDAlPCviCOsRUNsqCy8-_dq1kTgyvBBfl6SLVV4wCEN40T4rtf-uGjBdN0wLh7kvCB77sQsa4nUsjRklDwdJnLlnbOTjuPrSKXaT4Psh2fmm0BQeW9QOriFKMDdh81hBLRw-L0Wtph93VDTbWjXZ5GCNDBbjcdl_AGn7IliDEPEXhHRg5Lq_yw4UJ2xsAXyOGA2J3qvTzPn0hQ0kS2F4Ew9Dme-W1kG6gbZRbJf96CSOY8Xu6Nd6JQcobR20EPQYPhjZaHxGvV0Jfjh56QHxHg8ToCoE5f1Yy0GSlR0sny6sLJexcd9K6dIEzp2qD7jv6L2mS06dCCwMKcon_zbORGZejppaCD9bjsMWrVSZ_pRdc1G7mYrxd6Cgq1Z3cl8SQ6oOsIkgFHPUTsi7c9if9TJ6Y2M1_VX5C66QZfvyOAiiDja1XsNRJG75wBIj9JhqNq_1z_R8AMEvqvVBYieZyfjhdicGDbNLzWyuJ6r4rr1Dww3j8tvfSO8JyOtvrxYfNVXfsGNX3EAWIVGRMCStowKCbyELIfa_keXAkf5Q"}"""
        assertWhole(HuddleBackup.open(plain, CharArray(0)), backupKey = null)
        assertWhole(HuddleBackup.open(sealed, "correct horse".toCharArray()), BackupKey("al-KtvDsz6GXtWSXKFMwFg", 1_000, "aTjGbBr1v2yGT9jXRaD8kEIO-3OGZW0yITJz0nDvhbo"))
        assertNull(HuddleBackup.open(sealed, "correct horses".toCharArray()))
    }

    /** T-I2-3: CI prints the two sections the iPhone wrote, to be read here on the JVM as the sections above are. */
    @Test
    fun `a section written now reads back whole plain and sealed`() = runBlocking {
        val log = history(cards + long, plays)
        val plain = HuddleBackup.seal(full.copy(backupKey = null), log, random, photos = mapOf("f1" to photo))!!
        assertWhole(HuddleBackup.open(plain, CharArray(0)), backupKey = null)
        val key = HuddleBackup.newKey("correct horse".toCharArray(), random, rounds = 1_000)
        val sealed = HuddleBackup.seal(full.copy(backupKey = key), log, random, photos = mapOf("f1" to photo))!!
        assertWhole(HuddleBackup.open(sealed, "correct horse".toCharArray()), key)
        println("T-I2-3 plain section written here: $plain")
        println("T-I2-3 sealed section written here, key ${key.salt} ${key.key}: $sealed")
    }

    @Test
    fun `a section never holds the play log's write the cards were read to`() = runBlocking {
        val back = HuddleBackup.open(HuddleBackup.seal(full.copy(backupKey = null, playsRead = 42), history(cards, plays), random)!!, CharArray(0))
        assertNull(back!!.state.playsRead)
    }

    @Test
    fun `a card not played yet comes back so and one from a KJB before reads played`() = runBlocking {
        val new = Received("w8", "f1", 4_000, card, played = false)
        val back = HuddleBackup.open(HuddleBackup.seal(full.copy(backupKey = null), history(listOf(new), emptyList()), random)!!, CharArray(0))!!
        assertEquals(listOf<KeptCard>(new), back.cards)
        // 4.6.0's own line has no such key.
        val before = HuddleJson.encode(full.copy(inbox = listOf(new))).replace(",\"played\":false", "")
        assertEquals(listOf(true), HuddleJson.decode(before)!!.inbox.map { it.played })
    }

    @Test
    fun `a section made before the history came opens with its cards and plays as the history`() {
        // KJB v4 test builds (format 1): the whole state sealed as huddle.json keeps it, the newest 100 cards and 30 days of plays in it.
        val passphrase = "correct horse".toCharArray()
        val key = HuddleBackup.newKey(passphrase, random, rounds = 1_000)
        val box = HuddleCrypto.seal(HuddleCrypto.decode(key.key)!!, HuddleJson.encode(full.copy(outbox = emptyList(), backupKey = null)).encodeToByteArray(), "KJB Huddle 1 backup".encodeToByteArray(), random)
        val section = """{"format":1,"kdf":"pbkdf2-sha256","rounds":1000,"salt":"${key.salt}","box":"${HuddleCrypto.encode(box)}"}"""
        val back = HuddleBackup.open(section, passphrase)!!
        assertEquals(full.friends, back.state.friends)
        assertEquals(full.inbox, back.cards)
        assertEquals(full.plays, back.plays)
        assertTrue(back.state.inbox.isEmpty(), "the cards are the history's now")
    }

    @Test
    fun `a section that unpacks past what a backup holds opens to nothing plain or sealed`() = runBlocking<Unit> {
        // A few bytes in the zip can unpack to gigabytes: reading stops at the limit, as the play log's parts do.
        val key = HuddleBackup.newKey("correct horse".toCharArray(), random, rounds = 1_000)
        val plain = HuddleBackup.seal(full.copy(backupKey = null), history(cards, plays), random)!!
        val sealed = HuddleBackup.seal(full.copy(backupKey = key), history(cards, plays), random)!!
        assertNull(HuddleBackup.open(plain, CharArray(0), ZipLimits(partsBytes = 100)))
        assertNull(HuddleBackup.open(sealed, "correct horse".toCharArray(), ZipLimits(partsBytes = 100)))
        assertNotNull(HuddleBackup.open(plain, CharArray(0)))
        assertNotNull(HuddleBackup.open(sealed, "correct horse".toCharArray()))
    }

    @Test
    fun `one line past what a backup entry holds stops the reading there before it is read whole`() {
        // Made by hand: one endless line would fill the memory before its end was ever counted.
        val packed = Buffer()
        GzipSink(packed).buffer().use { out ->
            out.writeUtf8(HuddleJson.encode(HuddleState(name = "Wren"))).writeByte('\n'.code)
            out.writeUtf8("x".repeat(4_096)).writeByte('\n'.code)
        }
        val section = """{"format":2,"lines":"${HuddleCrypto.encode(packed.readByteArray())}"}"""
        assertEquals("Wren", HuddleBackup.open(section, CharArray(0))?.state?.name, "a line it cannot read is left out")
        assertNull(HuddleBackup.open(section, CharArray(0), ZipLimits(entryBytes = 1_024)))
    }

    @Test
    fun `a section with bytes after its gzip end opens to nothing a second gzip member too`() {
        // No KJB writer adds them; the reader before Okio passed over them (design F-Z1).
        val packed = Buffer()
        GzipSink(packed).buffer().use { it.writeUtf8(HuddleJson.encode(HuddleState(name = "Wren"))).writeByte('\n'.code) }
        val whole = packed.readByteArray()
        fun section(bytes: ByteArray) = """{"format":2,"lines":"${HuddleCrypto.encode(bytes)}"}"""
        assertEquals("Wren", HuddleBackup.open(section(whole), CharArray(0))?.state?.name)
        assertNull(HuddleBackup.open(section(whole + byteArrayOf(0)), CharArray(0)))
        assertNull(HuddleBackup.open(section(whole + whole), CharArray(0)))
    }
}
