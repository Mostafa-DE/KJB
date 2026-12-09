package app.lyrify.huddle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import java.security.SecureRandom
import kotlin.random.Random

/**
 * The iPhone's curve check ([P256Field], design 5.3) against Android's, which reads the point with BigInteger: the same
 * answer for every edge and for 100,000 points made from real keys, their near misses and random bytes.
 */
class P256FieldTest {
    private val random = Random(20261209)
    private val p = BigInteger("ffffffff00000001000000000000000000000000ffffffffffffffffffffffff", 16)
    private val gx = BigInteger("6b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c296", 16)
    private val gy = BigInteger("4fe342e2fe1a7f9b8ee7eb4a7c0f9e162bce33576b315ececbb6406837bf51f5", 16)

    private fun point(prefix: Int, x: BigInteger, y: BigInteger): ByteArray = byteArrayOf(prefix.toByte()) + bytes(x) + bytes(y)

    /** [n], below 2^256, as 32 big-endian bytes. */
    private fun bytes(n: BigInteger): ByteArray = n.toByteArray().takeLast(32).toByteArray().let { ByteArray(32 - it.size) + it }

    private fun assertSame(point: ByteArray) =
        assertEquals(point.joinToString("") { "%02x".format(it) }, HuddleCrypto.isPublicKey(point), P256Field.isPublicKey(point))

    @Test
    fun `the field check agrees on every edge`() {
        val top = BigInteger.ONE.shiftLeft(256) - BigInteger.ONE
        val edges = listOf(
            point(4, gx, gy) to true,
            point(4, gx, p - gy) to true,
            point(4, gx, gy + BigInteger.ONE) to false,
            point(2, gx, gy) to false,
            point(3, gx, gy) to false,
            byteArrayOf(2) + bytes(gx) to false,
            byteArrayOf(3) + bytes(gx) to false,
            point(0, gx, gy) to false,
            point(5, gx, gy) to false,
            point(4, gx, gy).copyOf(64) to false,
            point(4, gx, gy) + byteArrayOf(0) to false,
            ByteArray(0) to false,
            point(4, p, gy) to false,
            point(4, gx, p) to false,
            point(4, p + BigInteger.ONE, gy) to false,
            point(4, top, top) to false,
            point(4, BigInteger.ZERO, BigInteger.ZERO) to false,
            point(4, p - BigInteger.ONE, BigInteger.ZERO) to false,
        )
        edges.forEach { (point, valid) ->
            assertEquals(valid, HuddleCrypto.isPublicKey(point))
            assertSame(point)
        }
    }

    @Test
    fun `the field check agrees on 100,000 points`() {
        val keys = List(200) { HuddleCrypto.keyPair(SecureRandom()).public }
        var valid = 0
        repeat(100_000) { n ->
            val key = keys[n % keys.size]
            val x = BigInteger(1, key.copyOfRange(1, 33))
            val y = BigInteger(1, key.copyOfRange(33, 65))
            val point = when (n % 5) {
                0 -> key
                1 -> point(4, x, p - y)
                2 -> key.copyOf().also { it[1 + random.nextInt(64)] = random.nextInt(256).toByte() }
                3 -> point(4, x, (y + BigInteger.valueOf(random.nextLong(1, 1_000))).mod(p))
                else -> byteArrayOf(4) + random.nextBytes(64)
            }
            if (P256Field.isPublicKey(point)) valid++
            assertSame(point)
        }
        assertTrue("$valid valid", valid >= 40_000)
    }
}
