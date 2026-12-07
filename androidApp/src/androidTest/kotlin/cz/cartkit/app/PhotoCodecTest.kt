package cz.cartkit.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Gainmap
import android.graphics.ImageDecoder
import android.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import cz.cartkit.app.media.PhotoCodec
import cz.cartkit.app.media.PhotoProfile
import cz.cartkit.app.media.TransferPhotoCodec
import cz.cartkit.shared.backup.ImportFailure
import cz.cartkit.shared.backup.ImportIssue
import cz.cartkit.shared.backup.inspectNativeJpeg
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream

@RunWith(AndroidJUnit4::class)
class PhotoCodecTest {
    private val cache get() = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir

    @Test
    @SdkSuppress(minSdkVersion = 34)
    fun ultraHdrPhotosAndThumbnailsPassRestoreInspection() {
        val dir = java.nio.file.Files.createTempDirectory(cache.toPath(), "gainmap-").toFile()
        try {
            val input = dir.resolve("ultra-hdr.jpg")
            val base = Bitmap.createBitmap(800, 600, Bitmap.Config.ARGB_8888)
            val gain = Bitmap.createBitmap(200, 150, Bitmap.Config.ARGB_8888)
            try {
                base.eraseColor(Color.GRAY)
                gain.eraseColor(Color.WHITE)
                base.gainmap = Gainmap(gain).apply {
                    setRatioMax(4f, 4f, 4f)
                    setDisplayRatioForFullHdr(4f)
                }
                input.outputStream().use { assertTrue(base.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
            } finally {
                base.recycle()
                gain.recycle()
            }
            try {
                TransferPhotoCodec.inspectNativeJpeg(input, PhotoProfile.ITEM.edge)
                fail("The unmodified Ultra HDR fixture passed restore inspection")
            } catch (e: ImportFailure) {
                assertTrue(e.issue == ImportIssue.PHOTO_METADATA || e.issue == ImportIssue.IMAGE)
            }
            for (profile in PhotoProfile.entries) {
                val decoded = PhotoCodec.read(ImageDecoder.createSource(input), profile.edge)
                try { assertTrue("Fixture must decode with its gainmap", decoded.hasGainmap()) }
                finally { decoded.recycle() }
                val prepared = PhotoCodec.prepare(ImageDecoder.createSource(input), dir, profile)
                try {
                    TransferPhotoCodec.inspectNativeJpeg(prepared.image, profile.edge)
                    TransferPhotoCodec.inspectNativeJpeg(prepared.thumb, profile.thumbEdge)
                } finally { prepared.discard() }
            }
        } finally { dir.deleteRecursively() }
    }

    @Test fun cropRejectsLongThinPageBeforeRegionDecode() {
        for ((w, h) in listOf(8193 to 32, 32 to 8193)) {
            val page = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
            val bytes = ByteArrayOutputStream()
            try { assertTrue(page.compress(Bitmap.CompressFormat.PNG, 100, bytes)) } finally { page.recycle() }
            try {
                cz.cartkit.app.flyers.decodeCrop(bytes.toByteArray(), cz.cartkit.shared.flyer.NormRect(0.0, 0.0, .5, .5)).recycle()
                fail("Accepted page of size ${w}x$h")
            } catch (_: IllegalArgumentException) { /* Page header rejected. */ }
        }
    }

    @Test fun logoDecoderChecksInputDimensionsBeforeResampling() {
        fun png(width: Int, height: Int): ByteArray {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565)
            val bytes = ByteArrayOutputStream()
            try { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes)) } finally { bitmap.recycle() }
            return bytes.toByteArray()
        }
        val output = java.io.File.createTempFile("logo-dimensions-", ".png", cache)
        try {
            for ((width, height) in listOf(5000 to 100, 100 to 5000, 4001 to 4000)) {
                val input = png(width, height)
                try {
                    cz.cartkit.app.media.TransferPhotoCodec.logo(input, output)
                    fail("Accepted logo of size ${width}x$height")
                } catch (_: IllegalArgumentException) { /* rejected by the header listener */ }
                assertEquals(0L, output.length())
            }
            cz.cartkit.app.media.TransferPhotoCodec.logo(png(1024, 1024), output)
            val image = android.graphics.BitmapFactory.decodeFile(output.path)
            try {
                assertEquals(512, image.width)
                assertEquals(512, image.height)
            } finally { image.recycle() }
        } finally { output.delete() }
    }

    @Test fun logoIsResampledAndReencoded() {
        val source = Bitmap.createBitmap(1024, 800, Bitmap.Config.ARGB_8888)
        val bytes = ByteArrayOutputStream()
        try { assertTrue(source.compress(Bitmap.CompressFormat.JPEG, 85, bytes)) } finally { source.recycle() }
        val output = java.io.File.createTempFile("logo-test-", ".png", cache)
        try {
            cz.cartkit.app.media.TransferPhotoCodec.logo(bytes.toByteArray(), output)
            val bitmap = android.graphics.BitmapFactory.decodeFile(output.path)
            try {
                assertEquals(512, bitmap.width)
                assertEquals(400, bitmap.height)
                assertTrue(output.length() <= cz.cartkit.shared.chain.LogoPolicy.MAX_BYTES)
            } finally { bitmap.recycle() }
        } finally { output.delete() }
    }

    @Test fun jpegIsRotatedScaledAndStripped() {
        val dir = java.nio.file.Files.createTempDirectory(cache.toPath(), "exif-test-").toFile()
        try {
            val source = dir.resolve("input.jpg")
            val bitmap = Bitmap.createBitmap(2400, 1200, Bitmap.Config.ARGB_8888)
            Canvas(bitmap).drawColor(Color.RED)
            source.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
            bitmap.recycle()
            ExifInterface(source).apply {
                setAttribute(ExifInterface.TAG_MODEL, "Test camera")
                setAttribute(ExifInterface.TAG_GPS_LATITUDE, "50/1,0/1,0/1")
                setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N")
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
                saveAttributes()
            }
            val prepared = PhotoCodec.prepare(ImageDecoder.createSource(source), dir)
            for ((file, edge) in listOf(prepared.image to 1600, prepared.thumb to 512)) {
                val image = android.graphics.BitmapFactory.decodeFile(file.path)
                assertEquals(edge / 2, image.width)
                assertEquals(edge, image.height)
                image.recycle()
                ExifInterface(file).apply {
                    assertNull(getAttribute(ExifInterface.TAG_MODEL))
                    assertNull(getAttribute(ExifInterface.TAG_GPS_LATITUDE))
                    assertNotEquals(ExifInterface.ORIENTATION_ROTATE_90,
                        getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED))
                }
            }
        } finally { dir.deleteRecursively() }
    }

    @Test fun rotatedPngAndWebpRegionsMatchTheDisplayedPage() {
        // Generated with Pillow: 80×40 red, green and blue rectangles, TIFF orientation 6.
        val samples = listOf(
            "png" to ("iVBORw0KGgoAAAANSUhEUgAAAFAAAAAoCAIAAADmAupWAAAAGmVYSWZNTQAqAAAACAABARIAAwAA" +
                "AAEABgAAAAAAANZnS2kAAABVSURBVHic7dGBDQAgDMOwwuV8Pr6gUogf6KKtnFRMaXd3ZnsMpjOY" +
                "zmA6g+kMpjOYzmA6g+kMplvJtG946rsPG0xnMJ3BdAbTGUxnMJ3BdAbTGUx3ASzhA033pxU0AAAA" +
                "AElFTkSuQmCC"),
            "webp" to ("UklGRmoAAABXRUJQVlA4WAoAAAAIAAAATwAAJwAAVlA4TCoAAAAvT8AJABcwgAKCIv9HExAU+T/a" +
                "/Ad3BogESDjpSYeStUX0fwIqI7fHHQFFWElGGgAAAE1NACoAAAAIAAEBEgADAAAAAQAGAAAAAAAA")
        )
        for ((format, encoded) in samples) {
            val bytes = java.util.Base64.getDecoder().decode(encoded)
            val decoded = cz.cartkit.app.flyers.decodePage(bytes, 80)
            val shown = try { requireNotNull(decoded.copy(Bitmap.Config.ARGB_8888, false)) }
                finally { decoded.recycle() }
            try {
                val area = cz.cartkit.shared.flyer.NormRect(.5, 0.0, .5, 1.0)
                val crop = cz.cartkit.app.flyers.decodeCrop(bytes, area)
                try {
                    assertEquals(format, shown.width / 2, crop.width)
                    assertEquals(format, shown.height, crop.height)
                    for (y in listOf(crop.height / 4, crop.height * 3 / 4)) {
                        val x = crop.width / 2
                        assertEquals(format, shown.getPixel(shown.width / 2 + x, y), crop.getPixel(x, y))
                    }
                } finally { crop.recycle() }
            } finally { shown.recycle() }
        }
    }

    @Test fun rotatedRegionUsesDisplayCoordinatesAndItemScaling() {
        val dir = java.nio.file.Files.createTempDirectory(cache.toPath(), "oriented-crop-").toFile()
        try {
            val file = dir.resolve("page.jpg")
            val bitmap = Bitmap.createBitmap(2000, 400, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.BLUE)
                Canvas(bitmap).drawRect(0f, 0f, 2000f, 200f, android.graphics.Paint().apply { color = Color.RED })
                file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
            } finally { bitmap.recycle() }
            ExifInterface(file).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
                saveAttributes()
            }
            // After clockwise rotation the top half is on the right.
            val crop = cz.cartkit.app.flyers.decodeCrop(file.readBytes(), cz.cartkit.shared.flyer.NormRect(.5, 0.0, .5, 1.0))
            try {
                assertEquals(200, crop.width)
                assertEquals(2000, crop.height)
                val center = crop.getPixel(100, 1000)
                assertTrue(Color.red(center) > 200 && Color.blue(center) < 40)
                val photo = PhotoCodec.prepare(crop, dir, PhotoProfile.ITEM)
                try {
                    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    android.graphics.BitmapFactory.decodeFile(photo.image.path, bounds)
                    assertEquals(160, bounds.outWidth)
                    assertEquals(1600, bounds.outHeight)
                } finally { photo.discard() }
            } finally { crop.recycle() }
        } finally { dir.deleteRecursively() }
    }

    @Test fun regionCropStripsMetadataAndBoundsTheThumbnail() {
        val dir = java.nio.file.Files.createTempDirectory(cache.toPath(), "crop-").toFile()
        try {
            val file = dir.resolve("page.jpg")
            val bitmap = Bitmap.createBitmap(2000, 3000, Bitmap.Config.ARGB_8888)
            val noise = java.util.Random(23)
            val row = IntArray(bitmap.width)
            try {
                for (y in 0 until bitmap.height) {
                    for (x in row.indices) row[x] = noise.nextInt() or Color.BLACK
                    bitmap.setPixels(row, 0, row.size, 0, y, row.size, 1)
                }
                file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 80, it)) }
            } finally { bitmap.recycle() }
            ExifInterface(file).apply {
                setAttribute(ExifInterface.TAG_GPS_LATITUDE, "50/1,0/1,0/1")
                setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N")
                saveAttributes()
            }
            val crop = cz.cartkit.app.flyers.decodeCrop(file.readBytes(), cz.cartkit.shared.flyer.NormRect(.1, .2, .6, .3))
            val photo = try {
                assertEquals(1200, crop.width)
                assertEquals(900, crop.height)
                PhotoCodec.prepare(crop, dir, PhotoProfile.ITEM)
            } finally { crop.recycle() }
            try {
                TransferPhotoCodec.inspectNativeJpeg(photo.image, 1600)
                TransferPhotoCodec.inspectNativeJpeg(photo.thumb, 256)
                assertTrue(photo.thumb.length() in 1..50_000L)
            } finally { photo.discard() }
            assertEquals(2, cz.cartkit.app.flyers.cropSample(3000, 3000))
        } finally { dir.deleteRecursively() }
    }

    private fun monochromePage(output: java.io.OutputStream, width: Int, height: Int) {
        DataOutputStream(output).use { png ->
            png.writeLong(-8552249625308161526L)
            fun chunk(type: String, data: ByteArray) {
                val key = type.toByteArray(Charsets.US_ASCII)
                png.writeInt(data.size)
                png.write(key)
                png.write(data)
                png.writeInt(CRC32().apply { update(key); update(data) }.value.toInt())
            }
            val header = ByteArrayOutputStream()
            DataOutputStream(header).apply {
                writeInt(width); writeInt(height); write(byteArrayOf(1,0,0,0,0))
            }
            chunk("IHDR", header.toByteArray())
            val data = ByteArrayOutputStream()
            DeflaterOutputStream(data).use { deflater ->
                val line = ByteArray(1 + (width + 7) / 8)
                repeat(height) { deflater.write(line) }
            }
            chunk("IDAT", data.toByteArray())
            chunk("IEND", byteArrayOf())
        }
    }

    @Test fun largeRegionUsesTheSmallestPowerOfTwoSample() {
        val page = ByteArrayOutputStream().also { monochromePage(it, 6000, 6000) }.toByteArray()
        val decoded = cz.cartkit.app.flyers.decodeCrop(page, cz.cartkit.shared.flyer.NormRect(.25, .25, .5, .5))
        try {
            assertEquals(1500, decoded.width)
            assertEquals(1500, decoded.height)
        } finally { decoded.recycle() }
    }

    @Test fun oversizedHeaderRejectedBeforePixelAllocation() {
        // Valid 1-bit grayscale PNG, 41 MP. Build one scanline at a time.
        val file = java.io.File.createTempFile("dimension-test-", ".png", cache)
        try {
            file.outputStream().use { monochromePage(it, 8200, 5000) }
            val header = file.readBytes().also {
                java.nio.ByteBuffer.wrap(it).putInt(16, 20_000).putInt(20, 20_000)
                    .putInt(29, CRC32().apply { update(it, 12, 17) }.value.toInt())
            }
            try {
                cz.cartkit.app.flyers.decodeCrop(header, cz.cartkit.shared.flyer.NormRect(0.0, 0.0, .1, .1))
                fail("Oversized crop source accepted")
            } catch (_: IllegalArgumentException) { }
            try {
                PhotoCodec.read(ImageDecoder.createSource(file), 1600)
                fail("Oversized input accepted")
            } catch (_: IllegalArgumentException) { /* header policy */ }
        } finally { file.delete() }
    }
}
