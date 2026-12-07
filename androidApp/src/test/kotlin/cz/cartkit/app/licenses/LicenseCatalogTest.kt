package cz.cartkit.app.licenses

import cz.cartkit.app.R
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LicenseCatalogTest {
    @Test fun bundledRuntimeComponentsHaveReadableLicenseDocuments() {
        val assets = File("src/main/assets/licenses")
        val catalog = LicenseCatalog({ requireNotNull(assets.list()) }, { File(assets, it).inputStream() })
        val entries = (catalog.entries() as LicenseResult.Loaded).value.associateBy { it.component }
        // Runtime libraries documented in docs/zavislosti.md. Build tools and test runners are separate.
        val expected = mapOf(
            "AndroidX" to listOf("androidx.activity:activity-compose", "androidx.browser:browser",
                "androidx.collection:collection", "androidx.compose.foundation:foundation", "androidx.compose.ui:ui",
                "androidx.compose.material3:material3", "androidx.core:core", "androidx.core:core-remoteviews",
                "androidx.datastore:datastore-preferences", "androidx.glance:glance-appwidget",
                "androidx.lifecycle:lifecycle-service", "androidx.lifecycle:lifecycle-viewmodel",
                "androidx.profileinstaller:profileinstaller", "androidx.room:room-runtime", "androidx.work:work-runtime-ktx"),
            "CameraX" to listOf("androidx.camera:camera-core", "androidx.camera:camera-camera2",
                "androidx.camera:camera-lifecycle", "androidx.camera:camera-view"),
            "Kotlin" to listOf("org.jetbrains.kotlin:kotlin-stdlib", "org.jetbrains.kotlinx:kotlinx-coroutines-core",
                "org.jetbrains.kotlinx:kotlinx-coroutines-android", "org.jetbrains.kotlinx:kotlinx-serialization-core",
                "org.jetbrains.kotlinx:kotlinx-serialization-json"),
            "SQLDelight" to listOf("app.cash.sqldelight:runtime", "app.cash.sqldelight:android-driver"),
            "OkHttp" to listOf("com.squareup.okhttp3:okhttp"),
            "Okio" to listOf("com.squareup.okio:okio"),
            "ZXing" to listOf("com.google.zxing:core", "io.github.zxing-cpp:android"),
            "Bouncy Castle" to listOf("org.bouncycastle:bcprov-jdk18on", "The Legion of the Bouncy Castle"),
            "Protobuf" to listOf("androidx.glance:glance-appwidget-external-protobuf",
                "androidx.datastore:datastore-preferences-external-protobuf", "Copyright 2008 Google Inc."),
            "libyuv" to listOf("Copyright 2011 The LibYuv Project Authors"),
            "libc++" to listOf("LLVM Exceptions to the Apache 2.0 License"),
            "Tesseract4Android" to listOf("Apache License"), "Tesseract" to listOf("Apache License"),
            "tessdata_fast" to listOf("ces.traineddata", "eng.traineddata", "Apache License"),
            "libpng" to listOf("PNG"), "libjpeg" to listOf("Independent JPEG Group"),
            "Leptonica" to listOf("Leptonica"), "Manrope" to listOf("SIL OPEN FONT LICENSE"),
            "JetBrainsMono" to listOf("SIL OPEN FONT LICENSE"),
        )
        for ((component, markers) in expected) {
            val entry = requireNotNull(entries[component]) { "Missing license document for $component" }
            val text = (catalog.read(entry) as LicenseResult.Loaded).value
            for (marker in markers) assertTrue(marker in text, "$component: $marker")
            if (entry.license == "Apache-2.0") assertTrue("END OF TERMS AND CONDITIONS" in text, component)
        }
    }

    @Test fun catalogCoversReleaseInventoryAndPreservesUpstreamNotice() {
        val inventory = File("src/test/resources/licenses-inventory.txt").readLines()
            .filter { it.isNotBlank() && !it.startsWith('#') }
            .map { it.split('\t') }
        assertTrue(inventory.all { it.size == 3 && it.none(String::isBlank) })
        assertEquals(inventory.size, inventory.distinctBy { it.first() }.size)
        val assets = File("src/main/assets/licenses")
        val catalog = LicenseCatalog({ requireNotNull(assets.list()) }, { File(assets, it).inputStream() })
        val entries = (catalog.entries() as LicenseResult.Loaded).value
        assertEquals(inventory.map { it.last() }.filterNot { it == "-" }.toSet(), entries.map { it.file }.toSet())
        for (entry in entries) {
            val text = (catalog.read(entry) as LicenseResult.Loaded).value
            assertTrue(text.isNotBlank(), entry.file)
            if (entry.license == "Apache-2.0") assertTrue("END OF TERMS AND CONDITIONS" in text, entry.file)
        }

        // Hash of the complete META-INF/NOTICE.md from jakarta.inject-api:2.0.1 (also in the APK).
        val noticeDocument = inventory.single { it[1] == "META-INF/NOTICE.md" }.last()
        val notice = (catalog.read(entries.single { it.file == noticeDocument }) as LicenseResult.Loaded)
            .value.substringAfter("META-INF/NOTICE.md\n\n", missingDelimiterValue = "")
        val digest = MessageDigest.getInstance("SHA-256").digest(notice.toByteArray()).toHexString()
        assertEquals("992ed62dd3ee17d73ce6a4a5e02dd0fed9eb326bf386aa5304e6a512214df540", digest)
    }

    @Test fun listFiltersSortsAndSplitsAtFirstHyphen() {
        val catalog = LicenseCatalog(
            { arrayOf("libpng-libpng-2.0.txt", "unused.xml", "Solo.txt", "Leptonica-BSD-2-Clause.txt") },
            { error("Listing must not open documents") },
        )
        val entries = (catalog.entries() as LicenseResult.Loaded).value
        assertEquals(listOf("Leptonica", "libpng", "Solo"), entries.map { it.component })
        assertEquals(listOf("BSD-2-Clause", "libpng-2.0", ""), entries.map { it.license })
    }

    @Test fun paragraphsJoinWrappedLinesAndPreserveTextWithinLines() {
        val text = "\r\n  First  sentence\r\ncontinues.  \r\n \t\n\nSecond.\n"
        assertEquals(listOf("First  sentence continues.", "Second."), licenseParagraphs(text))
    }

    @Test fun listEntriesKeepTheirLineBreaksInsideOneParagraph() {
        for (text in listOf(
            "    Simon-Pierre Cadieux\n    Eric S. Raymond\n    Mans Rullgard",
            "Simon-Pierre Cadieux\nEric S. Raymond\nMans Rullgard",
            "- first\n* second\n3. third",
        )) {
            assertEquals(listOf(text.lines().joinToString("\n") { it.trim() }), licenseParagraphs(text))
        }
    }

    @Test fun ijgConditionsStartNewLinesAndJoinWrappedText() {
        val conditions = listOf(
            "conditions:",
            """(1) If any part of the source code for this software is distributed, then this
                |README file must be included, with this copyright and no-warranty notice
                |unaltered; and any additions, deletions, or changes to the original files
                |must be clearly indicated in accompanying documentation.""".trimMargin(),
            """(2) If only executable code is distributed, then the accompanying
                |documentation must state that "this software is based in part on the work of
                |the Independent JPEG Group".""".trimMargin(),
            """(3) Permission for use of this software is granted only if the user accepts
                |full responsibility for any undesirable consequences; the authors accept
                |NO LIABILITY for damages of any kind.""".trimMargin(),
        )
        val expected = conditions.joinToString("\n") { it.replace('\n', ' ') }
        assertEquals(listOf(expected), licenseParagraphs(conditions.joinToString("\n")))
    }

    @Test fun commonIndentOfLibpngDisclaimerIsOneParagraph() {
        val lines = listOf(
            "There is no warranty against interference with your enjoyment of",
            "the library or against infringement.  There is no warranty that our",
            "efforts or the library will fulfill any of your particular purposes",
            "or needs.  This library is provided with all faults, and the entire",
            "risk of satisfactory quality, performance, accuracy, and effort is",
            "with the user.",
        )
        assertEquals(listOf(lines.joinToString(" ")), licenseParagraphs(lines.joinToString("\n") { "    $it" }))
    }

    private val entry = LicenseEntry("Example-MIT.txt")
    private fun read(input: InputStream) = LicenseCatalog({ arrayOf(entry.file) }, { input }).read(entry)

    @Test fun acceptsExactly256KiBAndPreservesUtf8AndLineEndings() {
        val text = "ě\r\n".repeat(65_536)
        val data = text.toByteArray()
        assertEquals(256 * 1024, data.size)
        assertEquals(LicenseResult.Loaded(text), read(data.inputStream()))
    }

    @Test fun oneExtraByteReturnsOnlyLocalizedErrorAndClosesStream() {
        val input = object : ByteArrayInputStream(ByteArray(256 * 1024 + 30)) {
            var closed = false
            override fun close() { closed = true }
        }
        assertEquals(LicenseResult.Error(R.string.licenses_too_large), read(input))
        assertEquals(29, input.available())
        assertEquals(true, input.closed)
    }

    @Test fun partialReadThenIOExceptionReturnsOnlyLocalizedError() {
        val input = object : InputStream() {
            var started = false
            override fun read(): Int = error("Expected buffered read")
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (started) throw IOException("Private diagnostic")
                started = true
                buffer[offset] = 65
                return 1
            }
        }
        assertEquals(LicenseResult.Error(R.string.licenses_read_error), read(input))
    }

    @Test fun listingIOExceptionReturnsLocalizedError() {
        val catalog = LicenseCatalog({ throw IOException() }, { error("Unexpected open") })
        assertEquals(LicenseResult.Error(R.string.licenses_read_error), catalog.entries())
    }
}
