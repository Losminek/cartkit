package cz.cartkit.shared.card

import java.nio.file.Files
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.uuid.Uuid
import org.testng.annotations.Test

class PhotoFilesTest {
    @Test fun replaceAndDeleteCollectBothSizesOnlyForUnreferencedPhotos() {
        val root = Files.createTempDirectory("photo-test").toFile()
        try {
            val store = PhotoFiles(root)
            val input = root.resolve("input").apply { writeBytes(byteArrayOf(123)) }
            val owner = Uuid.random()
            fun publish() = store.publish(PhotoGroup.CARD, owner, PhotoSlot.FRONT, input, input)
            val old = publish()
            val current = publish()
            val file = store.resolve(PhotoGroup.CARD, owner, current)
            assertFailsWith<IllegalArgumentException> { store.resolve(PhotoGroup.CARD, Uuid.random(), old) }
            assertFailsWith<IllegalArgumentException> { store.resolve(PhotoGroup.CARD, owner, "../x") }
            store.collect(PhotoGroup.CARD, setOf(current))
            assertTrue(file.exists() && store.thumbnail(file).exists())
            assertFalse(root.resolve(old).exists())
            assertFalse(store.thumbnail(root.resolve(old)).exists())
            store.collect(PhotoGroup.CARD, emptySet())
            assertFalse(file.exists() || store.thumbnail(file).exists())
        } finally { root.deleteRecursively() }
    }
}
