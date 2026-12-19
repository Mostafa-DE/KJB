package app.lyrify.huddle

import app.lyrify.SecureRandom
import app.lyrify.backup.ZipLimits
import kotlinx.coroutines.runBlocking
import okio.Buffer
import okio.GzipSink
import okio.buffer
import okio.use
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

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
    private class MemoryHuddleLog : HuddleLog {
        private val kept = ArrayList<KeptCard>()
        private val played = ArrayList<FriendPlay>()

        override suspend fun keep(cards: List<KeptCard>, plays: List<FriendPlay>, playsFrom: Long): Boolean {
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
        override suspend fun forget(friend: String): Boolean = error("not read by seal")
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

    /** T-I2-3: the two sections the iPhone wrote, from the `T-I2-3` lines of iOS CI's log (run none yet), read as the two above. */
    @Test
    fun `a section the iPhone wrote reads back whole on the JVM plain and sealed`() {
        val plain = ""
        val sealed = ""
        assertWhole(HuddleBackup.open(plain, CharArray(0)), backupKey = null)
        assertWhole(HuddleBackup.open(sealed, "correct horse".toCharArray()), BackupKey("", 1_000, ""))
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
