package cz.cartkit.shared.backup

import java.awt.color.ColorSpace
import java.awt.color.ICC_Profile
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals
import org.testng.annotations.DataProvider
import org.testng.annotations.Test

class JpegMarkerAcceptanceTest {
    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
    private fun segment(marker: Int, data: ByteArray): ByteArray {
        val length = data.size + 2
        return bytes(0xff, marker, length ushr 8, length) + data
    }

    private val app0 = segment(0xe0, "JFIF\u0000".encodeToByteArray() + bytes(1, 1, 0, 0, 1, 0, 1, 0, 0))
    private val app2 = segment(0xe2, "ICC_PROFILE\u0000".encodeToByteArray() + bytes(1, 1) +
        ICC_Profile.getInstance(ColorSpace.CS_GRAY).data)
    private val emptyComment = segment(0xfe, byteArrayOf())

    // Two constant 8x8 grayscale blocks. The usual one-bit codes represent DC difference
    // zero and end of AC band. Unused bits at the end of a scan or restart interval are ones.
    private fun jpeg(afterQuantization: ByteArray = byteArrayOf(), afterHuffman: ByteArray = byteArrayOf(),
                     betweenScans: ByteArray = byteArrayOf(), progressive: Boolean = false,
                     stuffed: Boolean = false): ByteArray {
        val image = ByteArrayOutputStream()
        image.write(bytes(0xff, 0xd8))
        image.write(segment(0xdb, bytes(0) + ByteArray(64) { 1 }))
        image.write(afterQuantization)
        image.write(segment(if (progressive) 0xc2 else 0xc0, bytes(8, 0, 8, 0, 16, 1, 1, 0x11, 0)))
        val table = bytes(1) + ByteArray(15) + bytes(0)
        // The stuffing case uses an eight-bit DC code for category 8, aligning +255 to a full byte.
        val dcTable = if (stuffed) ByteArray(16).apply { this[7] = 1 } + bytes(8) else table
        image.write(segment(0xc4, bytes(0) + dcTable + bytes(0x10) + table))
        image.write(afterHuffman)
        if (progressive || stuffed) image.write(segment(0xdd, bytes(0, 1))) // One block per interval.
        if (progressive) {
            image.write(segment(0xda, bytes(1, 1, 0, 0, 0, 0)))
            image.write(bytes(0x7f, 0xff, 0xd0, 0x7f))
            image.write(betweenScans)
            image.write(segment(0xda, bytes(1, 1, 0, 1, 63, 0)))
            image.write(bytes(0x7f, 0xff, 0xd0, 0x7f))
        } else {
            image.write(segment(0xda, bytes(1, 1, 0, 0, 63, 0)))
            if (stuffed) {
                val block = bytes(0, 0xff, 0, 0x7f)
                image.write(block + bytes(0xff, 0xd0) + block)
            } else image.write(0x0f)
        }
        image.write(bytes(0xff, 0xd9))
        return image.toByteArray()
    }

    @DataProvider(name = "acceptedMarkers")
    fun acceptedMarkers(): Array<Array<Any>> = arrayOf(
        arrayOf("complete DQT length field", jpeg()),
        arrayOf("complete DQT payload before APP0", jpeg(afterQuantization = app0)),
        arrayOf("segment length exactly two", jpeg(afterHuffman = emptyComment)),
        arrayOf("complete SOS header", jpeg(progressive = true)),
        arrayOf("stuffed scan terminated by EOI", jpeg(stuffed = true)),
        arrayOf("EOI at exact end of input", jpeg(afterHuffman = app2)),
        arrayOf("progressive scans with RST and intervening comment", jpeg(progressive = true, betweenScans = emptyComment)),
        arrayOf("APP0 and ICC_PROFILE between DQT and DHT", jpeg(afterQuantization = app0 + app2)),
        arrayOf("allowed marker after DHT", jpeg(afterHuffman = app0)),
    )

    @Test(dataProvider = "acceptedMarkers")
    fun reachesPixelDecoderOnce(name: String, data: ByteArray) {
        val jpeg = Files.createTempFile("marker-acceptance-", ".jpg").toFile()
        try {
            jpeg.writeBytes(data)
            var calls = 0
            val decoder = object : TransferImages by TestImages {
                override fun inspect(file: File, maxEdge: Int) {
                    assertEquals(jpeg, file)
                    assertEquals(1600, maxEdge)
                    calls++
                }
            }
            decoder.inspectNativeJpeg(jpeg, 1600)
            assertEquals(1, calls, name)
        } finally { Files.delete(jpeg.toPath()) }
    }
}
