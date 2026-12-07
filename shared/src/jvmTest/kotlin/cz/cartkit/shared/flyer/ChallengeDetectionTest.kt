package cz.cartkit.shared.flyer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.coroutines.runBlocking

class ChallengeDetectionTest {
    @Test fun unclosedTitlesHaveABoundedReadBudget() {
        val prefix = 64 * 1024
        val document = "<title  ".repeat(2 * 1024 * 1024 / 8)
        var reads = 0
        class Text(private val start: Int, override val length: Int) : CharSequence {
            override fun get(index: Int): Char {
                if (start + index >= prefix) fail("Detector read beyond the document header")
                if (++reads > 64 * prefix) fail("Detector exceeded the header read budget")
                return document[start + index]
            }

            override fun subSequence(startIndex: Int, endIndex: Int): CharSequence =
                Text(start + startIndex, endIndex - startIndex)

            override fun toString() = buildString {
                for (index in 0 until this@Text.length) append(this@Text[index])
            }
        }
        assertFalse(isChallenge(Text(0, document.length)))
    }

    @Test fun challengeTitleAtStartOfLargeDocumentIsRecognized() {
        val header = """<html><head><TITLE lang="cs">Kontrola CAPTCHA</TITLE></head>"""
        assertTrue(isChallenge(header + " ".repeat(64 * 1024)))
    }

    @Test fun htmlChallengeInPlaceOfAnImageIsReportedAsHttpFailure() = runBlocking {
        val body = "<html><title>Just a moment...</title></html>".encodeToByteArray().copyOf(PAGE_IMAGE_BYTES)
        val error = assertFailsWith<RecipeError> {
            pageImage(HttpPort { _, _, _ -> HttpResult(200, body) }, "lidl", "https://imgproxy.leaflets.schwarz/a")
        }
        assertEquals(FailureKind.HTTP_STATUS, error.kind)
        assertEquals(200, error.status)
    }
}
