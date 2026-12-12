package cz.cartkit.shared.card

import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.testng.annotations.Test

class StoreContrastTest {
    @Test fun wcagReferenceAndInkChoices() {
        assertEquals(21.0, contrastRatio(0L, 0xffffffL), 1e-8)
        assertEquals(1.0, contrastRatio(0x123456, 0x123456), 1e-8)
        assertEquals(4.478, contrastRatio(0x777777, 0xffffff), 0.001)
        assertEquals(0xffffffffL, storeInk(0x081225))
        assertEquals(0xff17130aL, storeInk(0xfde781))
        assertEquals(0xff000000L, storeInk(0x777777))
    }

    @Test fun darkensFromOriginalInTenPercentSteps() {
        assertEquals(StoreHeader(0xffcccccc, 0xff17130a), storeHeader(0xffffff))
        assertEquals(StoreHeader(0xffa2511d, 0xffffffff), storeHeader(0xe8742a))
    }

    @Test fun arbitraryStoreColorsKeepReadableType() {
        fun assertReadable(store: Long) {
            val header = storeHeader(store)
            assertTrue(contrastRatio(storeInk(store), store) >= 4.5)
            assertTrue(contrastRatio(header.ink, header.background) >= 4.5)
        }
        for (r in 0..255 step 17) for (g in 0..255 step 17) for (b in 0..255 step 17) {
            assertReadable(((r shl 16) or (g shl 8) or b).toLong())
        }
        assertReadable(0xfffff59dL)
        assertReadable(0xff2e7d32L)
    }
}
