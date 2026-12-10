package app.lyrify.huddle

import app.lyrify.SecureRandom
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Huddle's crypto: the RFC test vectors, key agreement both ways, sealed boxes that refuse any change, base64url. */
class HuddleCryptoTest {
    private val random = SecureRandom()

    @Test
    fun `HKDF-SHA256 gives RFC 5869's first test case`() {
        val okm = HuddleCrypto.hkdf(
            secret = ByteArray(22) { 0x0b },
            salt = hex("000102030405060708090a0b0c"),
            info = hex("f0f1f2f3f4f5f6f7f8f9"),
            length = 42,
        )
        assertContentEquals(hex("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865"), okm)
    }

    @Test
    fun `HKDF-SHA256 gives RFC 5869's third test case, without salt or info`() {
        val okm = HuddleCrypto.hkdf(ByteArray(22) { 0x0b }, ByteArray(0), ByteArray(0), 42)
        assertContentEquals(hex("8da4e775a563c18f715f802a063c5a31b8a11f5c5ee1879ec3454e5f3c738d2d9d201395faa4b61a96c8"), okm)
    }

    @Test
    fun `PBKDF2-HMAC-SHA256 gives RFC 7914's vector`() {
        val key = HuddleCrypto.passphraseKey("passwd".toCharArray(), "salt".encodeToByteArray(), 1)
        assertContentEquals(hex("55ac046e56e3089fec1691c22544b605f94185216dde0465e68b9d57c20dacbc"), key)
    }

    @Test
    fun `two phones agree on one secret, a third gets another`() {
        val a = HuddleCrypto.keyPair(random)
        val b = HuddleCrypto.keyPair(random)
        val c = HuddleCrypto.keyPair(random)
        assertEquals(HuddleCrypto.PUBLIC_KEY_BYTES, a.public.size)
        assertEquals(0x04.toByte(), a.public[0])
        val ab = HuddleCrypto.agree(a.private, b.public)
        assertNotNull(ab)
        assertEquals(32, ab!!.size)
        assertContentEquals(ab, HuddleCrypto.agree(b.private, a.public))
        assertFalse(ab.contentEquals(HuddleCrypto.agree(c.private, a.public)))
    }

    @Test
    fun `a public key that is not a point of P-256 is refused`() {
        val a = HuddleCrypto.keyPair(random)
        val b = HuddleCrypto.keyPair(random).public
        val offCurve = b.copyOf().also { it[64] = (it[64] + 1).toByte() }
        assertNull(HuddleCrypto.agree(a.private, offCurve))
        assertNull(HuddleCrypto.agree(a.private, b.copyOf(64)))
        assertNull(HuddleCrypto.agree(a.private, b.copyOf().also { it[0] = 0x02 }))
        assertNull(HuddleCrypto.agree(a.private, ByteArray(65).also { it[0] = 0x04 }))
    }

    @Test
    fun `a sealed box opens with its key and its associated data, and with nothing else`() {
        val key = ByteArray(32).also(random::nextBytes)
        val plain = "a made-up card".encodeToByteArray()
        val sealed = HuddleCrypto.seal(key, plain, "box-1".encodeToByteArray(), random)
        assertFalse(sealed.contentEquals(plain))
        assertContentEquals(plain, HuddleCrypto.open(key, sealed, "box-1".encodeToByteArray()))
        assertNull(HuddleCrypto.open(key, sealed, "box-2".encodeToByteArray()))
        assertNull(HuddleCrypto.open(ByteArray(32).also(random::nextBytes), sealed, "box-1".encodeToByteArray()))
        sealed.indices.forEach { i ->
            val changed = sealed.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }
            assertNull(HuddleCrypto.open(key, changed, "box-1".encodeToByteArray()), "byte $i")
        }
        assertNull(HuddleCrypto.open(key, sealed.copyOf(sealed.size - 1), "box-1".encodeToByteArray()))
        assertNull(HuddleCrypto.open(key, ByteArray(3), "box-1".encodeToByteArray()))
    }

    @Test
    fun `each seal takes a fresh nonce, so one card sealed twice never looks the same`() {
        val key = ByteArray(32).also(random::nextBytes)
        val one = HuddleCrypto.seal(key, "same".encodeToByteArray(), ByteArray(0), random)
        val two = HuddleCrypto.seal(key, "same".encodeToByteArray(), ByteArray(0), random)
        assertFalse(one.contentEquals(two))
        assertEquals(1 + 12 + 4 + 16, one.size)
    }

    @Test
    fun `base64url goes both ways without padding, and refuses what is not base64url`() {
        val bytes = ByteArray(65) { (it * 7).toByte() }
        val text = HuddleCrypto.encode(bytes)
        assertTrue(text.all { it.isLetterOrDigit() || it == '-' || it == '_' })
        assertEquals(87, text.length)
        assertContentEquals(bytes, HuddleCrypto.decode(text))
        assertNull(HuddleCrypto.decode("not base64!"))
        assertNull(HuddleCrypto.decode("ab+/"))
    }

    /**
     * T-i0-1's golden set made by HuddleCrypto and FileSeal on the JVM (ios/spike, ios-spike/spike/.../JvmVectors.kt; its
     * PKCS#8 has no public key): throwaway Wren and Auk keys, made for that file only.
     */
    @Test
    fun `the i0 golden vectors made on the JVM agree, derive and open the same here`() {
        fun bytes(text: String): ByteArray = HuddleCrypto.decode(text)!!
        val secret = bytes("NKL6A4C8Je2Cq9P8mRlVHZlG8vpW_f7nn6tA1Dg_O_0")
        assertContentEquals(secret, HuddleCrypto.agree(bytes("MEECAQAwEwYHKoZIzj0CAQYIKoZIzj0DAQcEJzAlAgEBBCD6lseE02cYWjcwQdKiObtRNpwb9Jf0WxH3NbCJK3iECw"), bytes("BGTiAx6Y5y6vUCzUSgEZo7lewjRNi0Vvk7z_BI19IXmKWX6YV7A2Qhzo60s2U4zRSlTI9nvxVQ05sqdMLyxLkrY")))
        val zero = HuddleCrypto.agree(bytes("MEECAQAwEwYHKoZIzj0CAQYIKoZIzj0DAQcEJzAlAgEBBCAy--It0FFd9651kco_uu4mX3hX9J0InayxmEj-NMK0yw"), bytes("BMIOeEOseFe0yt09xRnhhig70TqVjlM5HKMNfyCYpP3o5eLveJNm2v_SvrkLZroBc1N_-O_yjgRBOzFBSl3YLUE"))
        assertContentEquals(bytes("ABVqNQDCUeW-VIDfv4-F16Hil8cBqlvzmv7dEAhX6aM"), zero)
        assertEquals(0.toByte(), zero!![0])
        val derived = bytes("68N7D4R7t-FNJ7cJ303tMjfvEiMr6t6emuafakyG-69Pki_XpGUcl2GReASLxVjrvopIQo2Ih_kuBZeyyUXcjw")
        assertContentEquals(derived, HuddleCrypto.hkdf(secret, ByteArray(0), bytes("a2piLWh1ZGRsZS1zcGlrZQ"), derived.size))
        assertContentEquals(bytes("QXVrIHNheXMgaGkgdG8gV3Jlbg"), HuddleCrypto.open(bytes("68N7D4R7t-FNJ7cJ303tMjfvEiMr6t6emuafakyG-68"), bytes("AUz4lnus9SQ0Enw4ZaPrsedVSRxCyvCTfdSYEe5vMMKublVk5roLgw3kTtI590IV"), bytes("d3Jlbi1tYWlsYm94")))
        assertContentEquals(bytes("UtTYpGh6B4E0eILjs9MnzR6FLhPgKDCuK-Z2LweJznQ"), HuddleCrypto.passphraseKey("wren and auk backup".toCharArray(), bytes("daCOCiAtpneTbwY5-ZCeQA"), 210_000))
        val fileKey = bytes("GAAriOJOuHHb4ZuSTZ6DXJkrIXlBkHEK_DijkvkdHFI")
        val filePlain = bytes("nq4eNJyYS33ttY5wF70YvF6Uob1fMRkC14k_jpYacx9samWrsiV6ePhGDHms03FomEzXo9YQ1HW7sY6LlrXGPqi2u4I7Y2LNYDubT6YtEYDKdjaKzFlzV5AyLQ6pMtw6RIB8eVTMH8p1wfMa2WV8t0cljNctDnoUl15Kcagu9LTEOxTGmWuULeu_qnDjRvAZCReFE941NlkER2KmXjNp9cvMmbSLLc0PWfmHepQTKxiu4NiuvZOduGJG-4k7jjgpgKUB_X0Nhrv5VVmTX7Wo8EWKQ95Rc6PcHizN1E951MvmR5_b3KqTQI4bfn3jEwxLTVpdjB8RL-4nVpgRDGT-L70dseECEaDk1J9B5YQOaE1g6CJJaBOGiVsxx_qtVhqaq0eFQbJflkG1XuEg219BlghxkbkqhwGHZrwMCrzN0MNDsmqifeCIFPVegDe9DlfLLOqCis3CDncUgSCPK_GOCc2Y5i1J7SnaQB594duSSuOzuCPcJyigPKeUko4nIv0stqM_UdiPFEU7KwhQDoXWdvAJ_Znfb9lWW9H5ImIkt6cRAJ49EsZiO49uYrN-WHdPDIjArfpvcDkB7w56fQbXuZu3sxmA3WkpqMvdm1OeuZmggFxFcS7-6lxqbUptwGP3xvzPc0aNPhJ80f4vJQsf6HmP9VJZUa9NEC-ZVfbsQzlYFyb3NY6bgnka9Afcpl6MH5aSKTrgRQdiMXe4N3NvkoeyPft2zVy6GkgvJdaodvMtqSOIF9FhcpHGagdMigsZbdiWPjK-5BdeaFxV8UMKB6--vDc4M1K0iSrM2uVYfsbrVlRgwolHHl5w8_lCthcSEB6m1ILSaSXOf5zsRLHkNNs5bvyJryME2PO58CYCpp0aIzXtvczb3nCIE3Jnd74t-bifkZuOUTCpkFsBilD9ll7EDPDtIGU9HptZOizAxkhFXjL32zVBnI1Fi4yJygrydKmh3qp70CaxDGgSIXsfx8e4kn3d5QN9OdbNfHNiLTVX_oGZshWsokwcDtClm4AanbF1vBgr88EFs_W4Osv89mXNruWwlJoIsQcaXhb7s1FFE9qDYEdGvxrQkjrUf_1D0taSPqgYQA4hsfg4WC0GCStR43_herSarmwG5qMemguCfbajuWfci6yqhr4Fkjc8wUb3XQ0jYm5V2OCuPb1VjUsEkHN_E4zZStgsrH0Hf55UHK4323NC3DGNUDm1YNlHrYHAc8LtS1rEp3el2_kdcrjVXCigN63AIpPOWw4-MWz1MYEkPlcGjMs7sPzPDeu7iiI0ucjpQMt-u2TcqdiBhTb0lFT5x7oe44VtqAogf_DIEWmCsB-MXw")
        val fileSealed = bytes("yIbWUbycNwrko8Oz74O00DDOG92_V9AE7jPGT82MQiz-g5pNAAxVZSEFKVlm1VSQvMvfICsjSoYh-ow9uZELayyOghRKd2NV8WuAZswAqVE3UJXJo4vn6aZhKkKL7EvAFB2ConC5kuh9ZN-2lSxFv3Z-LmhLLqyIXbXR5MVR4dlA8aDlR-kIueMGp4IrNsG3JovAqN6rkhXKik46Gw2CCSbcLjtTUWbtSKqFdLr0OxTTM1MuWKSN3iHFbp-KBtClO_wWAHzwm0d9c7M7cISTFUcRSmOMSnmsQLG5HM3YqMIv03Xd3QSn2dBxz1gBwI5s0rE0bK6F2jxOBvOynxpK4lu90Sjs-_CQe_HXbjWaWU4Gufjn5BwiXYVI8SgN61ZqLmrpbpFpJA5efINZ6aLbdQCPA3sJvPxN1Tztvukz8zyG47Xrd3ZW0-aR7hZmYWwosXC7yQto6Cbb10Q9FiwpdwIOVm8Ghq1u24LSxTu8HJDuenA51rPZu6b7Vrs2OX39kqOZBXh97agMk-V6KaoAyDVkpfMj12u-WIC2ux-yqEmHLpgjkA95UveIxY6TD8ewDEvcywvFCMZN0gGghgPzSHlpNkjwrGgLqe8uAKhO6TVM44yVESbm2XrrwYdulM9x_zuttt-c9U88IoDDv10PtlEc2wBVlzRDvJ7IsnxLsBJrsQtGmEcvJ1ZPu4EP_TrwOKuXMsALl7uIDwVjXt42ls8sv7gZhZv2Y_pbwRehbeL9M_X_T2zBWzwrUL3gR-_P-QjpmfBzgl54k4Ubu1KCftOKEnNt4rX8KNJPElEXul0JVRiBBm1BnQ5N6wbwqlUZOiGKQZACD6h_jmn_G9exxMFbOrT_NK0ZKGX98wBWBRpWTwpfndChjVFpc8uDY9-_b57PMHvvWEYwimPk94T0kxSqEf6epjefLBQhZMrrA9IMoNX7KkcN2WADDbxflupOH2gGsaEcis1WfoYnwFTjAC2iZXglubYV1nhAt0xvzfHtGAKqUsL-fZPl1gKGOQjVd4nKaRXKeGsmH1BxC1c8XomA563Kzfx-ZK9FGZd9krjXjju0F0vNRahs-NT3_FAIx55PQcVMyT1kBJ_fRVeupmq5Yj6oxwMpQgS7BIMzbp-tcfan1QLcwEwpTqNGRXh-TCKld955f3MKF2gXiWbRNsJlrGYFBVQCCQJPxAzfvFo4qfk_-Eg2Pad-wJf7ZVAuUEEuHsJJmKMGDZKkcK2bPzWtRNfFA7xF85XP77uKTHN7thVNXS1AOtVI1wepn_y8m2x8B97JzUF5NgwD57buuSS2spXhYw49RfOPceRmO8GcNcwyY89uPdM8MDEO2vm5zTe9Tj0L05Y")
        assertContentEquals(fileSealed, FileSeal.seal(fileKey, 3, last = true, filePlain))
        assertContentEquals(filePlain, FileSeal.open(fileKey, 3, last = true, fileSealed))
    }

    private fun hex(text: String): ByteArray = text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
