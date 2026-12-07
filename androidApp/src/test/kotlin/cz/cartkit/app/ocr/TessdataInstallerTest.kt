package cz.cartkit.app.ocr

import cz.cartkit.shared.ocr.OcrFailure
import java.io.FileNotFoundException
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.test.*

class TessdataInstallerTest {
    @Test fun verifiesReusesAndRepairsModel() {
        val root = Files.createTempDirectory("ocr-model").toFile()
        try {
            val bytes = byteArrayOf(1, 2, 3)
            val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            val model = ModelAsset("test", 3, hash)
            var copies = 0
            val installer = TessdataInstaller(root, listOf(model)) { copies++; bytes.inputStream() }
            assertNull(installer.install())
            val file = root.resolve("tessdata/test.traineddata")
            assertEquals(3L, file.length())
            val marker = root.resolve("tessdata/.test.traineddata.verified")
            assertTrue(marker.setLastModified(marker.lastModified() - 10_000))
            val markerTime = marker.lastModified()
            assertNull(installer.install())
            assertEquals(markerTime, marker.lastModified())
            assertEquals(1, copies)
            val first = marker.readText()
            assertTrue(file.setLastModified(file.lastModified() - 10_000))
            assertNull(installer.install())
            assertNotEquals(first, marker.readText())
            assertEquals(1, copies)
            val verifiedAt = file.lastModified()
            file.writeBytes(byteArrayOf(3, 2, 1))
            assertTrue(file.setLastModified(verifiedAt + 5_000))
            assertNull(installer.install())
            assertEquals(2, copies)
            file.writeBytes(byteArrayOf())
            assertNull(installer.install())
            assertEquals(3, copies)
            file.delete()
            val missing = TessdataInstaller(root, listOf(model)) { throw FileNotFoundException() }
            assertEquals(OcrFailure.ENGINE, missing.install())
            val oversized = TessdataInstaller(root, listOf(model.copy(size = 17L * 1024 * 1024))) {
                ByteArray(17 * 1024 * 1024).inputStream()
            }
            assertEquals(OcrFailure.ENGINE, oversized.install())
            assertTrue(file.parentFile!!.list()!!.isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }
}
