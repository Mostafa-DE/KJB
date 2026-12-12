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
    fun `HKDF-SHA256 gives RFC 5869's third test case without salt or info`() {
        val okm = HuddleCrypto.hkdf(ByteArray(22) { 0x0b }, ByteArray(0), ByteArray(0), 42)
        assertContentEquals(hex("8da4e775a563c18f715f802a063c5a31b8a11f5c5ee1879ec3454e5f3c738d2d9d201395faa4b61a96c8"), okm)
    }

    @Test
    fun `PBKDF2-HMAC-SHA256 gives RFC 7914's vector`() {
        val key = HuddleCrypto.passphraseKey("passwd".toCharArray(), "salt".encodeToByteArray(), 1)
        assertContentEquals(hex("55ac046e56e3089fec1691c22544b605f94185216dde0465e68b9d57c20dacbc"), key)
    }

    @Test
    fun `two phones agree on one secret a third gets another`() {
        val a = HuddleCrypto.keyPair(random)
        val b = HuddleCrypto.keyPair(random)
        val c = HuddleCrypto.keyPair(random)
        assertEquals(HuddleCrypto.PUBLIC_KEY_BYTES, a.public.size)
        assertEquals(0x04.toByte(), a.public[0])
        val ab = HuddleCrypto.agree(a, b.public)
        assertNotNull(ab)
        assertEquals(32, ab.size)
        assertContentEquals(ab, HuddleCrypto.agree(b, a.public))
        assertFalse(ab.contentEquals(HuddleCrypto.agree(c, a.public)))
    }

    @Test
    fun `a public key that is not a point of P-256 is refused`() {
        val a = HuddleCrypto.keyPair(random)
        val b = HuddleCrypto.keyPair(random).public
        val offCurve = b.copyOf().also { it[64] = (it[64] + 1).toByte() }
        assertNull(HuddleCrypto.agree(a, offCurve))
        assertNull(HuddleCrypto.agree(a, b.copyOf(64)))
        assertNull(HuddleCrypto.agree(a, b.copyOf().also { it[0] = 0x02 }))
        assertNull(HuddleCrypto.agree(a, ByteArray(65).also { it[0] = 0x04 }))
    }

    /** T-I2-1: the field edges on every phone, through the shared field check and through agree. */
    @Test
    fun `the field check and agree refuse each bad point including a coordinate at or past p and a 33-byte encoding`() {
        val own = HuddleCrypto.keyPair(random)
        val p = "ffffffff00000001000000000000000000000000ffffffffffffffffffffffff"
        val refused = listOf(
            "04$p$GY", "04$GX$p", "04ffffffff00000001000000000000000000000001000000000000000000000000$GY", "04" + "ff".repeat(64),
            "02$GX", "03$GX", "05$GX$GY", "04$GX$GY" + "00", "04" + "${p.dropLast(2)}fe" + "00".repeat(32),
            // (0, √b) and (X5, 5) are on the curve, so (p, √b) and (X5, p + 5) are refused by the range checks alone.
            "04$p$ROOT_B", "04${X5}ffffffff00000001000000000000000000000001000000000000000000000004",
        )
        refused.forEach { point ->
            assertFalse(P256Field.isPublicKey(hex(point)), point)
            // Each phone's own check, which an invite's key goes through with nothing behind it (Invites.kt).
            assertFalse(HuddleCrypto.isPublicKey(hex(point)), point)
            assertNull(HuddleCrypto.agree(own, hex(point)), point)
        }
        listOf("04$GX$GY", "04${GX}b01cbd1c01e58065711814b583f061e9d431cca994cea1313449bf97c840ae0a", "04" + "00".repeat(32) + ROOT_B, "04$X5" + "00".repeat(31) + "05").forEach { point ->
            assertTrue(P256Field.isPublicKey(hex(point)), point)
            assertTrue(HuddleCrypto.isPublicKey(hex(point)), point)
            assertEquals(32, HuddleCrypto.agree(own, hex(point))?.size, point)
        }
    }

    /** A-4: the phone's random (on the iPhone cryptography-kotlin's, over the system's) is no constant and no short cycle. */
    @Test
    fun `the phone's random fills differ and give every byte value`() {
        val one = ByteArray(32).also(random::nextBytes)
        val two = ByteArray(32).also(random::nextBytes)
        assertFalse(one.contentEquals(two))
        assertFalse(one.all { it == 0.toByte() })
        val many = ByteArray(16_384).also(random::nextBytes)
        assertEquals(256, many.toSet().size)
    }

    @Test
    fun `a sealed box opens with its key and its associated data and with nothing else`() {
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
    fun `each seal takes a fresh nonce so one card sealed twice never looks the same`() {
        val key = ByteArray(32).also(random::nextBytes)
        val one = HuddleCrypto.seal(key, "same".encodeToByteArray(), ByteArray(0), random)
        val two = HuddleCrypto.seal(key, "same".encodeToByteArray(), ByteArray(0), random)
        assertFalse(one.contentEquals(two))
        assertEquals(1 + 12 + 4 + 16, one.size)
    }

    @Test
    fun `base64url goes both ways without padding and refuses what is not base64url`() {
        val bytes = ByteArray(65) { (it * 7).toByte() }
        val text = HuddleCrypto.encode(bytes)
        assertTrue(text.all { it.isLetterOrDigit() || it == '-' || it == '_' })
        assertEquals(87, text.length)
        assertContentEquals(bytes, HuddleCrypto.decode(text))
        assertNull(HuddleCrypto.decode("not base64!"))
        assertNull(HuddleCrypto.decode("ab+/"))
    }

    /**
     * T-i0-1's golden set, made by HuddleCrypto and FileSeal on the JVM (ios/spike, ios-spike/spike/.../JvmVectors.kt), one
     * check per test so a refusal hides none of the rest. Throwaway Wren and Auk keys, made for that file only. Their PKCS#8
     * has no public key, which the iPhone adds before decoding (design 5.3, [Pkcs8]); a red agree on iOS goes back to A10.
     */
    @Test
    fun `the i0 JVM key agrees to its golden secret here`() {
        val secret = HuddleCrypto.agree(KeyPairBytes(bytes(WREN_PUBLIC), bytes(WREN_PRIVATE)), bytes(AUK_PUBLIC))
        assertNotNull(secret, "agree refused the JVM PKCS8 that has no public key: design 5.3's splice")
        assertContentEquals(bytes("NKL6A4C8Je2Cq9P8mRlVHZlG8vpW_f7nn6tA1Dg_O_0"), secret)
    }

    @Test
    fun `the i0 JVM pair whose secret starts with a zero byte agrees here`() {
        val zero = HuddleCrypto.agree(KeyPairBytes(bytes("BLUWacTPfaxatagO1dXtFtIrCkzJhAHRU_Wg2tiztLuihj32cJTjBMdqnUBZoYSnLlF3V0un1-583jMlwsnAPVA"), bytes("MEECAQAwEwYHKoZIzj0CAQYIKoZIzj0DAQcEJzAlAgEBBCAy--It0FFd9651kco_uu4mX3hX9J0InayxmEj-NMK0yw")), bytes("BMIOeEOseFe0yt09xRnhhig70TqVjlM5HKMNfyCYpP3o5eLveJNm2v_SvrkLZroBc1N_-O_yjgRBOzFBSl3YLUE"))
        assertNotNull(zero, "agree refused the JVM PKCS8 that has no public key: design 5.3's splice")
        assertContentEquals(bytes("ABVqNQDCUeW-VIDfv4-F16Hil8cBqlvzmv7dEAhX6aM"), zero)
        assertEquals(0.toByte(), zero[0])
    }

    @Test
    fun `the i0 HKDF vector made on the JVM derives the same here`() {
        val derived = bytes("68N7D4R7t-FNJ7cJ303tMjfvEiMr6t6emuafakyG-69Pki_XpGUcl2GReASLxVjrvopIQo2Ih_kuBZeyyUXcjw")
        assertContentEquals(derived, HuddleCrypto.hkdf(bytes("NKL6A4C8Je2Cq9P8mRlVHZlG8vpW_f7nn6tA1Dg_O_0"), ByteArray(0), bytes("a2piLWh1ZGRsZS1zcGlrZQ"), derived.size))
    }

    @Test
    fun `the i0 sealed box made on the JVM opens here`() {
        assertContentEquals(bytes("QXVrIHNheXMgaGkgdG8gV3Jlbg"), HuddleCrypto.open(bytes("68N7D4R7t-FNJ7cJ303tMjfvEiMr6t6emuafakyG-68"), bytes("AUz4lnus9SQ0Enw4ZaPrsedVSRxCyvCTfdSYEe5vMMKublVk5roLgw3kTtI590IV"), bytes("d3Jlbi1tYWlsYm94")))
    }

    @Test
    fun `the i0 passphrase key made on the JVM over 210000 rounds is the same here`() {
        assertContentEquals(bytes("UtTYpGh6B4E0eILjs9MnzR6FLhPgKDCuK-Z2LweJznQ"), HuddleCrypto.passphraseKey("wren and auk backup".toCharArray(), bytes("daCOCiAtpneTbwY5-ZCeQA"), 210_000))
    }

    @Test
    fun `the i0 FileSeal record made on the JVM seals and opens the same here`() {
        val fileKey = bytes("GAAriOJOuHHb4ZuSTZ6DXJkrIXlBkHEK_DijkvkdHFI")
        val filePlain = bytes("nq4eNJyYS33ttY5wF70YvF6Uob1fMRkC14k_jpYacx9samWrsiV6ePhGDHms03FomEzXo9YQ1HW7sY6LlrXGPqi2u4I7Y2LNYDubT6YtEYDKdjaKzFlzV5AyLQ6pMtw6RIB8eVTMH8p1wfMa2WV8t0cljNctDnoUl15Kcagu9LTEOxTGmWuULeu_qnDjRvAZCReFE941NlkER2KmXjNp9cvMmbSLLc0PWfmHepQTKxiu4NiuvZOduGJG-4k7jjgpgKUB_X0Nhrv5VVmTX7Wo8EWKQ95Rc6PcHizN1E951MvmR5_b3KqTQI4bfn3jEwxLTVpdjB8RL-4nVpgRDGT-L70dseECEaDk1J9B5YQOaE1g6CJJaBOGiVsxx_qtVhqaq0eFQbJflkG1XuEg219BlghxkbkqhwGHZrwMCrzN0MNDsmqifeCIFPVegDe9DlfLLOqCis3CDncUgSCPK_GOCc2Y5i1J7SnaQB594duSSuOzuCPcJyigPKeUko4nIv0stqM_UdiPFEU7KwhQDoXWdvAJ_Znfb9lWW9H5ImIkt6cRAJ49EsZiO49uYrN-WHdPDIjArfpvcDkB7w56fQbXuZu3sxmA3WkpqMvdm1OeuZmggFxFcS7-6lxqbUptwGP3xvzPc0aNPhJ80f4vJQsf6HmP9VJZUa9NEC-ZVfbsQzlYFyb3NY6bgnka9Afcpl6MH5aSKTrgRQdiMXe4N3NvkoeyPft2zVy6GkgvJdaodvMtqSOIF9FhcpHGagdMigsZbdiWPjK-5BdeaFxV8UMKB6--vDc4M1K0iSrM2uVYfsbrVlRgwolHHl5w8_lCthcSEB6m1ILSaSXOf5zsRLHkNNs5bvyJryME2PO58CYCpp0aIzXtvczb3nCIE3Jnd74t-bifkZuOUTCpkFsBilD9ll7EDPDtIGU9HptZOizAxkhFXjL32zVBnI1Fi4yJygrydKmh3qp70CaxDGgSIXsfx8e4kn3d5QN9OdbNfHNiLTVX_oGZshWsokwcDtClm4AanbF1vBgr88EFs_W4Osv89mXNruWwlJoIsQcaXhb7s1FFE9qDYEdGvxrQkjrUf_1D0taSPqgYQA4hsfg4WC0GCStR43_herSarmwG5qMemguCfbajuWfci6yqhr4Fkjc8wUb3XQ0jYm5V2OCuPb1VjUsEkHN_E4zZStgsrH0Hf55UHK4323NC3DGNUDm1YNlHrYHAc8LtS1rEp3el2_kdcrjVXCigN63AIpPOWw4-MWz1MYEkPlcGjMs7sPzPDeu7iiI0ucjpQMt-u2TcqdiBhTb0lFT5x7oe44VtqAogf_DIEWmCsB-MXw")
        val fileSealed = bytes("yIbWUbycNwrko8Oz74O00DDOG92_V9AE7jPGT82MQiz-g5pNAAxVZSEFKVlm1VSQvMvfICsjSoYh-ow9uZELayyOghRKd2NV8WuAZswAqVE3UJXJo4vn6aZhKkKL7EvAFB2ConC5kuh9ZN-2lSxFv3Z-LmhLLqyIXbXR5MVR4dlA8aDlR-kIueMGp4IrNsG3JovAqN6rkhXKik46Gw2CCSbcLjtTUWbtSKqFdLr0OxTTM1MuWKSN3iHFbp-KBtClO_wWAHzwm0d9c7M7cISTFUcRSmOMSnmsQLG5HM3YqMIv03Xd3QSn2dBxz1gBwI5s0rE0bK6F2jxOBvOynxpK4lu90Sjs-_CQe_HXbjWaWU4Gufjn5BwiXYVI8SgN61ZqLmrpbpFpJA5efINZ6aLbdQCPA3sJvPxN1Tztvukz8zyG47Xrd3ZW0-aR7hZmYWwosXC7yQto6Cbb10Q9FiwpdwIOVm8Ghq1u24LSxTu8HJDuenA51rPZu6b7Vrs2OX39kqOZBXh97agMk-V6KaoAyDVkpfMj12u-WIC2ux-yqEmHLpgjkA95UveIxY6TD8ewDEvcywvFCMZN0gGghgPzSHlpNkjwrGgLqe8uAKhO6TVM44yVESbm2XrrwYdulM9x_zuttt-c9U88IoDDv10PtlEc2wBVlzRDvJ7IsnxLsBJrsQtGmEcvJ1ZPu4EP_TrwOKuXMsALl7uIDwVjXt42ls8sv7gZhZv2Y_pbwRehbeL9M_X_T2zBWzwrUL3gR-_P-QjpmfBzgl54k4Ubu1KCftOKEnNt4rX8KNJPElEXul0JVRiBBm1BnQ5N6wbwqlUZOiGKQZACD6h_jmn_G9exxMFbOrT_NK0ZKGX98wBWBRpWTwpfndChjVFpc8uDY9-_b57PMHvvWEYwimPk94T0kxSqEf6epjefLBQhZMrrA9IMoNX7KkcN2WADDbxflupOH2gGsaEcis1WfoYnwFTjAC2iZXglubYV1nhAt0xvzfHtGAKqUsL-fZPl1gKGOQjVd4nKaRXKeGsmH1BxC1c8XomA563Kzfx-ZK9FGZd9krjXjju0F0vNRahs-NT3_FAIx55PQcVMyT1kBJ_fRVeupmq5Yj6oxwMpQgS7BIMzbp-tcfan1QLcwEwpTqNGRXh-TCKld955f3MKF2gXiWbRNsJlrGYFBVQCCQJPxAzfvFo4qfk_-Eg2Pad-wJf7ZVAuUEEuHsJJmKMGDZKkcK2bPzWtRNfFA7xF85XP77uKTHN7thVNXS1AOtVI1wepn_y8m2x8B97JzUF5NgwD57buuSS2spXhYw49RfOPceRmO8GcNcwyY89uPdM8MDEO2vm5zTe9Tj0L05Y")
        assertContentEquals(fileSealed, FileSeal.seal(fileKey, 3, last = true, filePlain))
        assertContentEquals(filePlain, FileSeal.open(fileKey, 3, last = true, fileSealed))
    }

    @Test
    fun `a JVM PKCS8 with no public key gets its point and still agrees to the i0 secret`() {
        val short = bytes(WREN_PRIVATE)
        val spliced = Pkcs8.withPublicKey(short, bytes(WREN_PUBLIC))
        assertContentEquals(hex(PKCS8_HEAD) + short.copyOfRange(35, 67) + hex("a144034200") + bytes(WREN_PUBLIC), spliced)
        assertContentEquals(bytes("NKL6A4C8Je2Cq9P8mRlVHZlG8vpW_f7nn6tA1Dg_O_0"), HuddleCrypto.agree(KeyPairBytes(bytes(WREN_PUBLIC), spliced!!), bytes(AUK_PUBLIC)))
    }

    @Test
    fun `a PKCS8 that names its curve but has no public key gets its point after the curve`() {
        val scalar = bytes(WREN_PRIVATE).copyOfRange(35, 67)
        val spliced = Pkcs8.withPublicKey(hex("304d020100${ALGORITHM}043330310201010420") + scalar + hex(CURVE), bytes(WREN_PUBLIC))
        assertContentEquals(hex("308193020100${ALGORITHM}047930770201010420") + scalar + hex("${CURVE}a144034200") + bytes(WREN_PUBLIC), spliced)
        assertContentEquals(bytes("NKL6A4C8Je2Cq9P8mRlVHZlG8vpW_f7nn6tA1Dg_O_0"), HuddleCrypto.agree(KeyPairBytes(bytes(WREN_PUBLIC), spliced!!), bytes(AUK_PUBLIC)))
    }

    @Test
    fun `a PKCS8 that has its public key passes through byte for byte`() {
        val scalar = bytes(WREN_PRIVATE).copyOfRange(35, 67)
        listOf(
            hex(PKCS8_HEAD) + scalar + hex("a144034200") + bytes(WREN_PUBLIC),
            hex("308193020100${ALGORITHM}047930770201010420") + scalar + hex("${CURVE}a144034200") + bytes(WREN_PUBLIC),
        ).forEach { full -> assertContentEquals(full, Pkcs8.withPublicKey(full, bytes(WREN_PUBLIC))) }
    }

    @Test
    fun `a key that is not a P-256 PKCS8 or a point off P-256 is refused`() {
        val short = bytes(WREN_PRIVATE)
        val point = bytes(WREN_PUBLIC)
        val full = hex(PKCS8_HEAD) + short.copyOfRange(35, 67) + hex("a144034200") + point
        // The full layout's length takes one byte more, so its fields sit one later.
        listOf(short to 0, full to 1).forEach { (key, at) ->
            key.indices.forEach { size -> assertNull(Pkcs8.withPublicKey(key.copyOf(size), point), "${key.size} bytes cut to $size") }
            assertNull(Pkcs8.withPublicKey(key + 0.toByte(), point), "a byte after the key")
            assertNull(Pkcs8.withPublicKey(key.copyOf().also { it[1] = 0x80.toByte() }, point), "an indefinite length")
            assertNull(Pkcs8.withPublicKey(key.copyOf().also { it[1] = 0x84.toByte() }, point), "a four-byte length")
            assertNull(Pkcs8.withPublicKey(key.copyOf().also { it[4 + at] = 1 }, point), "PKCS8 version 1")
            assertNull(Pkcs8.withPublicKey(key.copyOf().also { it[25 + at] = 8 }, point), "another curve")
            assertNull(Pkcs8.withPublicKey(key.copyOf().also { it[32 + at] = 0 }, point), "ECPrivateKey version 0")
        }
        val scalar = short.copyOfRange(35, 67)
        assertNull(Pkcs8.withPublicKey(hex("308193020100${ALGORITHM}047930770201010420") + scalar + hex("a144034200") + point + hex(CURVE), point), "the public key before the curve")
        assertNull(Pkcs8.withPublicKey(hex("3059020100${ALGORITHM}043f303d0201010420") + scalar + hex(CURVE + CURVE), point), "the curve twice")
        assertNull(Pkcs8.withPublicKey(hex("3040020100${ALGORITHM}04263024020101041f") + scalar.copyOf(31), point), "a 31-byte scalar")
        assertNull(Pkcs8.withPublicKey(hex("3043020100${ALGORITHM}042930250201010420") + scalar + hex("0500"), point), "an element after the key in its OCTET STRING")
        assertNull(Pkcs8.withPublicKey(short, point.copyOf().also { it[64] = (it[64] + 1).toByte() }), "a point off the curve")
        assertNull(Pkcs8.withPublicKey(short, point.copyOf(64)), "a 64-byte point")
    }

    @Test
    fun `a PKCS8 whose curve field names another curve or holds junk is refused`() {
        val scalar = bytes(WREN_PRIVATE).copyOfRange(35, 67)
        assertNull(Pkcs8.withPublicKey(hex("304a020100${ALGORITHM}0430302e0201010420") + scalar + hex("a00706052b81040022"), bytes(WREN_PUBLIC)), "P-384")
        assertNull(Pkcs8.withPublicKey(hex("304d020100${ALGORITHM}043330310201010420") + scalar + hex("a00a00000000000000000000"), bytes(WREN_PUBLIC)), "junk")
    }

    @Test
    fun `a PKCS8 with attributes is refused`() {
        assertNull(Pkcs8.withPublicKey(hex("3043020100${ALGORITHM}042730250201010420") + bytes(WREN_PRIVATE).copyOfRange(35, 67) + hex("a000"), bytes(WREN_PUBLIC)))
    }

    /** The iPhone adds whatever point is stored with the key. The printed line says which way this phone's provider went. */
    @Test
    fun `a wrong own point never changes the secret it is ignored or refused`() {
        val wrong = bytes(AUK_PUBLIC)
        assertNotNull(Pkcs8.withPublicKey(bytes(WREN_PRIVATE), wrong))
        val secret = HuddleCrypto.agree(KeyPairBytes(wrong, bytes(WREN_PRIVATE)), bytes(AUK_PUBLIC))
        println("a wrong own point with the i0 JVM key: ${if (secret == null) "refused" else "ignored, the secret unchanged"}")
        if (secret != null) assertContentEquals(bytes("NKL6A4C8Je2Cq9P8mRlVHZlG8vpW_f7nn6tA1Dg_O_0"), secret)
    }

    private fun bytes(text: String): ByteArray = HuddleCrypto.decode(text)!!

    private fun hex(text: String): ByteArray = text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    internal companion object {
        const val WREN_PRIVATE = "MEECAQAwEwYHKoZIzj0CAQYIKoZIzj0DAQcEJzAlAgEBBCD6lseE02cYWjcwQdKiObtRNpwb9Jf0WxH3NbCJK3iECw"
        const val WREN_PUBLIC = "BOqDhtG_oWbaG-18Iwu6JIOMj55wUH5fRrwvb7LsEHt3nB5paIZZlnv1_Ocd7_SATr9wHgN662BsxCET9TmM_NA"
        const val AUK_PUBLIC = "BGTiAx6Y5y6vUCzUSgEZo7lewjRNi0Vvk7z_BI19IXmKWX6YV7A2Qhzo60s2U4zRSlTI9nvxVQ05sqdMLyxLkrY"

        /** id-ecPublicKey with prime256v1, and the curve as RFC 5915's `[0]`. */
        const val ALGORITHM = "301306072a8648ce3d020106082a8648ce3d030107"
        const val CURVE = "a00a06082a8648ce3d030107"

        /** P-256's base point, a point on the curve. */
        const val GX = "6b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c296"
        const val GY = "4fe342e2fe1a7f9b8ee7eb4a7c0f9e162bce33576b315ececbb6406837bf51f5"

        /** A square root of P-256's b: the y of the curve's point with x = 0. */
        const val ROOT_B = "66485c780e2f83d72433bd5d84a06bb6541c2af31dae871728bf856a174f93f4"

        /** The x of a curve point whose y is 5. */
        const val X5 = "d7325d7646cd60d80a92738ceb345f844cffaf35841022cab176f692de8de1d7"

        /** A P-256 PKCS#8 up to its 32-byte scalar, in the layout with the public key and no curve. */
        const val PKCS8_HEAD = "308187020100${ALGORITHM}046d306b0201010420"
    }
}
