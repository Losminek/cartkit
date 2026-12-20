package cz.cartkit.shared.watch

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import cz.cartkit.shared.ShoppingRepository
import cz.cartkit.shared.db.NakupyDatabase
import cz.cartkit.shared.flyer.*
import java.nio.file.Files
import java.util.Properties
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.*
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking

class FlyerCacheConcurrencyTest {
    private val day = "2026-12-10"
    private val meta = FlyerMeta("issue", "Víkend", day, day, null)
    private val key = FlyerKey("lidl", "", meta.id)

    private fun withConnections(journal: String, block: (SqlDriver, SqlDriver) -> Unit) {
        val dir = Files.createTempDirectory("flyer-concurrency").toFile()
        val url = "jdbc:sqlite:" + dir.resolve("cache.db").absolutePath
        val properties = Properties().apply {
            setProperty("journal_mode", journal)
            setProperty("busy_timeout", "0")
        }
        try {
            JdbcSqliteDriver(url, properties).use { reader ->
                NakupyDatabase.Schema.create(reader)
                JdbcSqliteDriver(url, properties).use { writer -> block(reader, writer) }
            }
        } finally { dir.deleteRecursively() }
    }

    @Test fun writerCanCommitWhileSearchIsPausedDuringMatching() = withConnections("DELETE") { reader, writer ->
        val cache = ShoppingRepository(reader, Clock.System).flyers
        cache.success(key.chain, key.branch, listOf(meta), 1)
        cache.publishPages(key, listOf(PageRef(7, emptyMap(), "Máslo")), NoWatchImages)
        val matching = CountDownLatch(1)
        val resume = CountDownLatch(1)
        runBlocking {
            val result = async(Dispatchers.IO) {
                var checks = 0
                cache.searchDownloaded(mapOf(key.chain to key.branch), "maslo", day) {
                    if (++checks == 2) {
                        matching.countDown()
                        assertTrue(resume.await(10, TimeUnit.SECONDS))
                    }
                }
            }
            try {
                assertTrue(matching.await(5, TimeUnit.SECONDS))
                val changed = runCatching { writer.execute(null, "UPDATE flyerCache SET name = 'Nové'", 0).value }
                assertEquals(1L, changed.getOrNull(), changed.exceptionOrNull()?.message)
            } finally { resume.countDown() }
            assertEquals(meta.name, result.await().hits.single().flyerName)
        }
    }

    @Test fun firstPublicationCannotMixOldRowsWithTheNewReceipt() = withConnections("WAL") { reader, writer ->
        val publisher = ShoppingRepository(writer, Clock.System).flyers
        var published = false
        val interleaved = object : SqlDriver by reader {
            override fun <R> executeQuery(identifier: Int?, sql: String, mapper: (SqlCursor) -> QueryResult<R>,
                                          parameters: Int, binders: (SqlPreparedStatement.() -> Unit)?): QueryResult<R> {
                val rows = reader.executeQuery(identifier, sql, mapper, parameters, binders)
                if (!published && "FROM flyerCache" in sql && "listed = 1" in sql) {
                    published = true
                    publisher.success(key.chain, key.branch, listOf(meta), 42)
                }
                return rows
            }
        }
        val cache = ShoppingRepository(interleaved, Clock.System).flyers
        val before = cache.storedList(key.chain, key.branch, day)
        assertTrue(published)
        assertTrue(before.rows.isEmpty())
        assertNull(before.receipt)
        val after = cache.storedList(key.chain, key.branch, day)
        assertEquals(listOf(meta), after.rows)
        assertEquals(42L, after.receipt?.succeededAt)
    }
}
