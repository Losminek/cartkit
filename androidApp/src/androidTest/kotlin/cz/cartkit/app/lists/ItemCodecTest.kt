package cz.cartkit.app.lists

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import cz.cartkit.app.media.PhotoCodec
import cz.cartkit.app.media.PhotoProfile
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import kotlin.random.Random

@RunWith(AndroidJUnit4::class)
class ItemCodecTest {
    private val storage = ListStorageRule()
    @get:Rule val rule: TestRule = storage

    @Test fun itemRotationAndMetadata() {
        val jpeg = storage.root.resolve("input.jpg")
        val bitmap = Bitmap.createBitmap(2400, 1200, Bitmap.Config.ARGB_8888)
        try { jpeg.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) } }
        finally { bitmap.recycle() }
        ExifInterface(jpeg).apply {
            setAttribute(ExifInterface.TAG_MODEL, "Test camera")
            setAttribute(ExifInterface.TAG_GPS_LATITUDE, "50/1,0/1,0/1")
            setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N")
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            saveAttributes()
        }
        val photo = PhotoCodec.prepare(ImageDecoder.createSource(jpeg), storage.root, PhotoProfile.ITEM)
        for ((file, edge) in listOf(photo.image to 1600, photo.thumb to 256)) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            assertEquals(edge / 2, bounds.outWidth)
            assertEquals(edge, bounds.outHeight)
            ExifInterface(file).apply {
                assertNull(getAttribute(ExifInterface.TAG_MODEL))
                assertNull(getAttribute(ExifInterface.TAG_GPS_LATITUDE))
                assertNull(getAttribute(ExifInterface.TAG_GPS_LATITUDE_REF))
                assertNotEquals(ExifInterface.ORIENTATION_ROTATE_90, getAttributeInt(ExifInterface.TAG_ORIENTATION, 0))
            }
        }
        assertTrue(photo.thumb.length() in 1..50_000L)
    }

    @Test fun noisyTwelveMegapixelPhotoFitsThumbnailBudget() {
        val jpeg = storage.root.resolve("noise.jpg")
        val bitmap = Bitmap.createBitmap(4000, 3000, Bitmap.Config.ARGB_8888)
        val random = Random(42)
        val row = IntArray(bitmap.width)
        try {
            for (y in 0 until bitmap.height) {
                for (x in row.indices) row[x] = random.nextInt() or (0xff shl 24)
                bitmap.setPixels(row, 0, row.size, 0, y, row.size, 1)
            }
            jpeg.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
        } finally { bitmap.recycle() }
        val photo = PhotoCodec.prepare(ImageDecoder.createSource(jpeg), storage.root, PhotoProfile.ITEM)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(photo.thumb.path, bounds)
        assertTrue(bounds.outWidth in 1..256 && bounds.outHeight in 1..256)
        assertTrue(photo.thumb.length() in 1..50_000L)
    }
}
