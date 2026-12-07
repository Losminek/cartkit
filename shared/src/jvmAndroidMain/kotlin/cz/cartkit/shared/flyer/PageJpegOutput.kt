package cz.cartkit.shared.flyer

import java.io.ByteArrayOutputStream
import java.io.IOException

/** Bound both accepted bytes and backing-array growth while the platform encoder writes. */
internal class PageJpegOutput : ByteArrayOutputStream() {
    var overflowed = false
        private set

    private fun reserve(length: Int) {
        if (length > PAGE_IMAGE_BYTES - count) {
            overflowed = true
            throw IOException("Page JPEG exceeds $PAGE_IMAGE_BYTES bytes")
        }
        val required = count + length
        if (required > buf.size) buf = buf.copyOf(maxOf(required, (buf.size * 2).coerceAtMost(PAGE_IMAGE_BYTES)))
    }

    override fun write(value: Int) {
        reserve(1)
        super.write(value)
    }

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        require(offset >= 0 && length >= 0 && offset <= bytes.size - length)
        reserve(length)
        super.write(bytes, offset, length)
    }
}
