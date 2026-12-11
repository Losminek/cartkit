package cz.cartkit.shared.net

import cz.cartkit.shared.chain.publicAddress
import java.math.BigInteger
import java.net.InetAddress
import java.net.UnknownHostException
import okhttp3.Dns
import kotlin.test.*

class PublicDnsTest {
    @Test fun publicAddressBlockBoundaries() {
        fun v4(a: Int, b: Int = 0, c: Int = 0, d: Int = 0) =
            BigInteger(1, byteArrayOf(a.toByte(), b.toByte(), c.toByte(), d.toByte()))
        fun v6(literal: String) = BigInteger(1, InetAddress.getByName(literal).address)
        fun checkRanges(size: Int, blocked: List<Pair<BigInteger, Int>>, outside: (BigInteger) -> Boolean) {
            val max = BigInteger.ONE.shiftLeft(size * 8) - BigInteger.ONE
            val ranges = blocked.map { (first, prefix) ->
                first..(first + BigInteger.ONE.shiftLeft(size * 8 - prefix) - BigInteger.ONE)
            }
            for (range in ranges) {
                for (n in listOf(range.start - BigInteger.ONE, range.start, range.endInclusive, range.endInclusive + BigInteger.ONE)) {
                    if (n.signum() < 0 || n > max) continue
                    val bytes = ByteArray(size) { i -> n.shiftRight(8 * (size - i - 1)).toByte() }
                    assertEquals(!outside(n) && ranges.none { n in it }, publicAddress(bytes), n.toString(16))
                }
            }
        }
        checkRanges(4, listOf(v4(0) to 8, v4(10) to 8, v4(100,64) to 10, v4(127) to 8,
            v4(169,254) to 16, v4(172,16) to 12, v4(192) to 24, v4(192,0,2) to 24,
            v4(192,31,196) to 24, v4(192,52,193) to 24, v4(192,88,99) to 24,
            v4(192,168) to 16, v4(192,175,48) to 24, v4(198,18) to 15, v4(198,51,100) to 24,
            v4(203,0,113) to 24, v4(224) to 4, v4(240) to 4, v4(255,255,255,255) to 32)) { false }

        val global = v6("2000::")..(v6("4000::") - BigInteger.ONE)
        checkRanges(16, listOf(v6("::") to 128, v6("::1") to 128, BigInteger("ffff00000000", 16) to 96,
            v6("64:ff9b:1::") to 48, v6("100::") to 64, v6("100:0:0:1::") to 64,
            v6("5f00::") to 16, v6("fc00::") to 7, v6("fe80::") to 10, v6("fec0::") to 10, v6("ff00::") to 8,
            v6("2001::") to 23, v6("2001:db8::") to 32, v6("2002::") to 16,
            v6("2620:4f:8000::") to 48, v6("3fff::") to 20)) { it !in global }
        fun check(literal: String, allowed: Boolean) =
            assertEquals(allowed, publicAddress(InetAddress.getByName(literal).address), literal)
        listOf("1fff:ffff::", "4000::", "::", "::1", "64:ff9b:1::", "100::", "100:0:0:1::",
            "5f00::", "fc00::", "fe80::", "fec0::", "ff00::", "64:ff9b::a00:1", "64:ff9b::7f00:1")
            .forEach { check(it, false) }
        listOf("2000::", "2001:200::", "3ffe::", "3fff:ffff:ffff:ffff:ffff:ffff:ffff:ffff",
            "64:ff9b::5db8:d822").forEach { check(it, true) }
        val mapped = ByteArray(16).apply { this[10] = -1; this[11] = -1; this[12] = 93 }
        assertFalse(publicAddress(mapped))
        for (size in listOf(0, 3, 5, 15, 17)) assertFalse(publicAddress(ByteArray(size)))
    }

    private fun dns(resolve: (String) -> List<InetAddress>) = object : Dns {
        override fun lookup(hostname: String) = resolve(hostname)
    }

    @Test fun filteredDnsDropsEveryNonPublicAnswer() {
        val privateIp = InetAddress.getByAddress(byteArrayOf(10, 0, 0, 1))
        val publicIp = InetAddress.getByAddress(byteArrayOf(93, 184.toByte(), 216.toByte(), 34))
        assertEquals(listOf(publicIp), PublicDns(dns { listOf(privateIp, publicIp) }).lookup("host.example"))
        assertNull(assertFailsWith<UnknownHostException> { PublicDns(dns { listOf(privateIp) }).lookup("host.example") }.message)
    }

}
