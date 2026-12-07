package cz.cartkit.shared.chain

import cz.cartkit.shared.list.ListDb
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import org.testng.annotations.Test

class LogoPathsTest : ListDb() {
    @Test fun clearingStoredPathsPreservesAttemptRecords() {
        val ids = ChainCatalog.entries.take(2).map { it.id }
        ids.forEachIndexed { index, id ->
            repo.recordLogo(id, "logos/$id.png", 1000L + index, 2, 1)
        }
        val before = ids.associateWith { assertNotNull(repo.logoRecord(it)) }
        repo.clearLogoPaths()
        for ((id, previous) in before) {
            assertEquals(previous.copy(path = null), repo.logoRecord(id))
        }
    }
}
