package cz.cartkit.app.flyers

import cz.cartkit.shared.chain.RasterType
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.testng.annotations.Test

class PageOrientationTest {
    @Test fun jpegApp1UsesTheViewerDecoderWithoutInterpretingTiff() {
        val app0 = byteArrayOf(-1, -40, -1, -32, 0, 4, 0, 0)
        val startOfScan = byteArrayOf(-1, -38)
        assertFalse(useDisplayDecoder(app0 + startOfScan, RasterType.JPEG))
        assertTrue(useDisplayDecoder(app0 + byteArrayOf(-1, -31, 0, 2) + startOfScan, RasterType.JPEG))
        assertTrue(useDisplayDecoder(app0.copyOf(app0.size - 1), RasterType.JPEG))
    }

    @Test fun chunkedFormatsSkipPixelPayloadsAndDelegateAllExifToTheViewer() {
        for (format in listOf(RasterType.PNG, RasterType.WEBP)) {
            val png = format == RasterType.PNG
            fun chunk(type: String, payload: ByteArray): ByteArray {
                val name = type.encodeToByteArray()
                val size = ByteBuffer.allocate(4).order(if (png) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN)
                    .putInt(payload.size).array()
                return if (png) size + name + payload + ByteArray(4)
                    else name + size + payload + ByteArray(payload.size % 2)
            }
            val tag = if (png) "eXIf" else "EXIF"
            val image = ByteArray(if (png) 8 else 12) + chunk(if (png) "IDAT" else "VP8L", (tag + "!").encodeToByteArray())
            assertFalse(useDisplayDecoder(image, format))
            assertTrue(useDisplayDecoder(image + chunk(tag, ByteArray(0)), format))
            assertTrue(useDisplayDecoder(image.copyOf(image.size - 2), format))
        }
    }
}
