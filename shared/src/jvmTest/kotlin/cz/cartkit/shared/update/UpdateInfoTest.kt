package cz.cartkit.shared.update

import kotlin.test.*
import org.testng.annotations.DataProvider
import org.testng.annotations.Test

internal const val PAGE = "https://www.daniel.losak.cz/cartkit"
internal const val REPO = "https://github.com/Losminek/cartkit"
internal val urls = UpdateUrls(PAGE, REPO)
internal val cert = "ab".repeat(32)
internal val document = """{"schema":1,"versionName":"1.0.1","versionCode":10001,"minSdk":29,"certSha256":"$cert","pageUrl":"$PAGE"}"""

class UpdateInfoTest {
    private fun parse(text: String) = parseUpdate(text.encodeToByteArray(), urls)
    private fun extra(member: String) = document.dropLast(1) + "," + member + "}"

    @Test fun schemaOne() {
        val apk = "$REPO/releases/download/v1.0.1/cartkit.apk"
        val text = extra(""""apkUrl":"$apk","released":"2026-12-05","sha256":"$cert","notes":{"cs":"Opravy","en":"Fixes"},"future":[true,null,-0.05e2]""")
        val info = assertNotNull(parse(text))
        assertEquals(apk, info.apkUrl)
        assertEquals("Fixes", info.notes["en"])
        assertEquals(cert, info.sha256)
        assertEquals(PAGE, info.pageUrl)
        assertNull(parse(document.replace(PAGE, apk)))
        assertNotNull(parse(document.replace("pageUrl", "apkUrl").replace(PAGE, apk)))
    }

    @DataProvider(name = "badManifests")
    fun badManifests(): Array<Array<String>> {
        val cases = listOf(
            document.replace("\"schema\":1,", ""), document.replace("\"schema\":1", "\"schema\":2"),
            document.replace("\"versionName\":\"1.0.1\",", ""), document.replace("1.0.1", "01.0.1"),
            document.replace("1.0.1", "1.100.1"), document.replace("1.0.1", "1.0.100"),
            document.replace("\"versionCode\":10001,", ""), document.replace("10001", "\"10001\""),
            document.replace("10001", "10002"), document.replace("10001", "10001.0"),
            document.replace("\"minSdk\":29,", ""), document.replace(":29", ":0"), document.replace(":29", ":true"),
            document.replace("\"certSha256\":\"$cert\",", ""), document.replace(cert, "aa"),
            document.replace(",\"pageUrl\":\"$PAGE\"", ""), document.replace("\"$PAGE\"", "null"),
            document.replace(PAGE, "$PAGE/x"), document.replace(PAGE, "$PAGE/"), document.replace("/cartkit", "/netkit"),
            document.replace(PAGE, "$PAGE?a"), document.replace(PAGE, "$PAGE#a"),
            extra(""""apkUrl":"$REPO/releases/latest/download/app.apk" """),
            extra(""""sha256":null"""), extra(""""released":2026"""), extra(""""released":"2026-19-05" """),
            extra(""""notes":[]"""), extra(""""notes":{"en":13}"""),
            extra(""""notes":{"cs":"abc\u202Edef"}"""), extra(""""notes":{"en":"abc\u0000def"}"""),
            extra(""""notes":{"cs":"${"a".repeat(510)}\u2066"}"""),
            extra(""""future":unquoted"""), extra(""""future":01"""), extra(""""future":"a\qb" """),
            extra(""""future":"a${'\t'}b" """), extra(""""schema":1"""), document + "{}", document.dropLast(1),
        )
        return cases.map { arrayOf(it) }.toTypedArray()
    }

    @Test(dataProvider = "badManifests") fun rejectsMalformedDocument(text: String) = assertNull(parse(text))

    @Test fun byteAndDepthBoundaries() {
        // Hranice je smlouva §2 (16 KiB), ne hodnota konstanty: změnu UPDATE_MAX_BYTES musí test zachytit.
        assertEquals(16_384, UPDATE_MAX_BYTES)
        val full = document.padEnd(16_384)
        assertNotNull(parse(full))
        assertNull(parse(full + " "))
        val invalidUtf8 = extra(""""future":"!" """).encodeToByteArray()
        invalidUtf8[invalidUtf8.indexOf('!'.code.toByte())] = 0xff.toByte()
        assertNull(parseUpdate(invalidUtf8, urls))
        fun nested(levels: Int) = extra(""""unknown":""" + "[".repeat(levels) + "]".repeat(levels))
        assertNotNull(parse(nested(15)))
        assertNull(parse(nested(16)))
    }

    @Test fun notesTrimByUnicodeCharacter() {
        val glyph = "🛒"
        fun notes(length: Int) = parse(extra(""""notes":{"cs":"${glyph.repeat(length)}"}"""))?.notes?.get("cs")
        assertEquals(glyph.repeat(500), notes(500))
        assertEquals(glyph.repeat(499) + "…", notes(501))
    }

    @Test fun assetPathsMustSurviveBrowserNormalization() {
        val path = "$REPO/releases/download/"
        for (tail in listOf("../x", "./x", ".%2E/x", "%2e/x", "v/%2f..", "v/%5C..", "%252e%252e/x", "v/x#frag")) {
            assertFalse(urls.allowsApk(path + tail), tail)
        }
        assertFalse(urls.allowsApk(path.replace("github.com", "user@github.com") + "v/app.apk"))
        assertFalse(urls.allowsApk(path.replace("github.com", "github.com:8443") + "v/app.apk"))
        assertTrue(urls.allowsApk(path.replace("github.com", "github.com:443") + "v/app.apk"))
    }

    @Test fun onlyCompatibleNewerVisibleVersionWithOneMatchingSigner() {
        val info = assertNotNull(parse(document))
        val formatted = cert.uppercase().chunked(2).joinToString(":")
        assertTrue(updateStatus(info, 10000, 29, 10000, listOf(formatted)))
        assertTrue(updateStatus(info.copy(certSha256 = formatted), 10000, 29, null, listOf(cert)))
        assertFalse(updateStatus(info, 10001, 29, null, listOf(cert)))
        assertFalse(updateStatus(info, 10002, 29, null, listOf(cert)))
        assertFalse(updateStatus(info, 10000, 28, null, listOf(cert)))
        assertFalse(updateStatus(info, 10000, 29, 10001, listOf(cert)))
        for (signers in listOf(emptyList(), listOf("ff".repeat(32)), listOf(cert, cert))) {
            assertFalse(updateStatus(info, 10000, 29, null, signers))
        }
    }

    @Test fun dueFromCompletion() {
        assertTrue(isUpdateCheckDue(null, 0))
        assertFalse(isUpdateCheckDue(10, 10 + 86_399_999))
        assertTrue(isUpdateCheckDue(10, 10 + 86_400_000))
        assertTrue(isUpdateCheckDue(10, 9))
    }
}
