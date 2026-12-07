package cz.cartkit.shared.chain

/** IANA special-purpose registries, 2025-10-09. Exclude every listed block, including anycast. */
fun publicAddress(address: ByteArray): Boolean {
    fun octet(i: Int) = address[i].toInt() and 255
    if (address.size == 4) {
        val a = octet(0)
        val b = octet(1)
        val c = octet(2)
        return when (a) {
            0, 10, 127 -> false
            100 -> b !in 64..127
            169 -> b != 254
            172 -> b !in 16..31
            192 -> when (b) {
                0 -> c != 0 && c != 2
                31 -> c != 196
                52 -> c != 193
                88 -> c != 99
                168 -> false
                175 -> c != 48
                else -> true
            }
            198 -> b !in 18..19 && !(b == 51 && c == 100)
            203 -> !(b == 0 && c == 113)
            else -> a < 224
        }
    }
    if (address.size != 16) return false
    fun word(i: Int) = (octet(i * 2) shl 8) or octet(i * 2 + 1)
    val first = word(0)
    val second = word(1)
    if (first == 0x64 && second == 0xff9b && (4..11).all { address[it] == 0.toByte() }) {
        return publicAddress(address.copyOfRange(12, 16))
    }
    return first in 0x2000..0x3fff && when (first) {
        0x2001 -> second >= 0x200 && second != 0xdb8
        0x2002 -> false
        0x2620 -> !(second == 0x4f && word(2) == 0x8000)
        0x3fff -> second >= 0x1000
        else -> true
    }
}
