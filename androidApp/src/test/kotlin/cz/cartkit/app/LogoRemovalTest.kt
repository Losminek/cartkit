package cz.cartkit.app

import cz.cartkit.app.cards.removeLogoFile
import cz.cartkit.shared.chain.*
import java.io.IOException
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.*
import org.testng.annotations.Test

class LogoRemovalTest {
    @Test fun secondMissingResponseClearsFileAndPathAtTheRecordedDeadline() = runBlocking {
        val dir = Files.createTempDirectory("logo-cache").toFile()
        try {
            val file = dir.resolve("market.png")
            file.writeBytes(byteArrayOf(1))
            var now = 1000L
            val clock = object : Clock {
                override fun now() = Instant.fromEpochMilliseconds(now)
            }
            val cache = object : LogoCache {
                var state = LogoAttempt()
                var path: String? = file.name
                override fun attempt(chain: String) = state
                override fun record(chain: String, attempt: LogoAttempt) { state = attempt }
                override fun remove(chain: String) = removeLogoFile(file) { path = null }
                override fun clear() = error("unexpected clear")
                override fun store(chain: String, bytes: ByteArray) = error("unexpected store")
            }
            val host = "logo.example.test"
            val service = LogoService(setOf("market"), LogoUrlSource { "https://$host/x" }, { setOf(host) },
                LogoTransport { _, consume -> consume(404, null, byteArrayOf().inputStream()) }, cache, clock)
            service.refresh("market")
            assertEquals(LogoAttempt(now + 30 * LogoPolicy.DAY, 0, 1), cache.state)
            assertEquals(file.name, cache.path)
            assertTrue(file.isFile)
            now = cache.state.next
            service.refresh("market")
            assertEquals(LogoAttempt(now + 30 * LogoPolicy.DAY, 0, 2), cache.state)
            assertNull(cache.path)
            assertFalse(file.exists())
        } finally { dir.deleteRecursively() }
    }

    @Test fun removalCommitsPathOnlyAfterFileIsGone() {
        val dir = Files.createTempDirectory("logo-remove").toFile()
        try {
            val file = dir.resolve("market.png")
            var path: String? = file.name
            file.writeBytes(byteArrayOf(1))
            repeat(2) {
                removeLogoFile(file) { assertFalse(file.exists()); path = null }
                assertNull(path)
            }
            path = file.name
            assertTrue(file.mkdir())
            file.resolve("child").writeBytes(byteArrayOf())
            assertFailsWith<IOException> { removeLogoFile(file) { path = null } }
            assertEquals(file.name, path)
        } finally { dir.deleteRecursively() }
    }
}
