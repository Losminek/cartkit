package cz.cartkit.shared.list

import app.cash.sqldelight.db.QueryResult
import cz.cartkit.shared.CatalogLinkResult
import cz.cartkit.shared.ListKind
import cz.cartkit.shared.ShoppingRepository
import cz.cartkit.shared.backup.encode
import cz.cartkit.shared.model.ShoppingList
import kotlin.test.*
import org.testng.annotations.Test

class AisleRepositoryTest : ListDb() {
    private fun count(table: String) = driver.executeQuery(null, "SELECT count(*) FROM $table", { cursor ->
        cursor.next()
        QueryResult.Value(cursor.getLong(0))
    }, 0).value

    private fun shop(branch: String): ShoppingList {
        repo.selectBranch("kaufland", branch, branch)
        return repo.createStoreList(branch, null, "kaufland", "Obchod", 42)
    }

    private fun trip(list: ShoppingList, names: List<String> = listOf("Sýr", "Máslo", "Čaj")) {
        for (name in names) {
            val item = repo.createListItem(list.id, name)
            assertTrue(repo.setItemChecked(list.id, item.id, true))
            millis += 60_000
        }
    }

    private fun closeTrip() {
        millis += 45 * 60_000
        repo.overview("2026-12-11")
    }

    @Test fun linkingKeepsLearnedAndPendingAisleRowsUnderTheSameStoreId() {
        val store = repo.createStore("Moje prodejna", 42)
        val list = repo.createShoppingList("Nákup", ListKind.STORE, storeId = store.id)
        repeat(2) { trip(list); closeTrip() }
        trip(list)
        val order = repo.aisleOrder(list.id)
        assertTrue(order.available)
        fun rowCounts() = listOf("aisleScope", "aisleRank", "aisleCheck").map {
            count("$it WHERE scope = '${store.id}'")
        }
        val counts = rowCounts()
        assertTrue(counts.all { it != null && it > 0 })
        assertEquals(CatalogLinkResult.LINKED, repo.linkStoreToChain(store.id, "lidl"))
        assertEquals(counts, rowCounts())
        assertEquals(order, repo.aisleOrder(list.id))
    }

    @Test fun branchTakesPrecedenceAfterTwoTripsAndSortingIsReadOnly() {
        val north = shop("101")
        trip(north)
        closeTrip()
        assertFalse(repo.aisleOrder(north.id).available)
        val south = shop("102")
        val reverse = listOf("Čaj", "Máslo", "Sýr")
        trip(south, reverse)
        closeTrip()
        val fallback = repo.aisleOrder(south.id)
        assertTrue(fallback.available)
        assertEquals(2L, fallback.sessions)
        for (name in listOf("Máslo", "Sýr", "Čaj")) repo.createListItem(south.id, name)
        val open = repo.itemsForList(south.id).filterNot { it.checked }
        // Opposite trips average to the same rank for all three store keys.
        assertEquals(open, fallback.sorted(open.reversed()))
        trip(south, reverse)
        closeTrip()
        val view = repo.aisleOrder(south.id)
        val snapshot = repo.snapshot()
        assertEquals(2L, view.sessions)
        assertEquals(reverse, view.sorted(open).map { it.text })
        assertEquals(3L, repo.aisleOrder(north.id).sessions)
        assertEquals(snapshot, repo.snapshot())
    }

    @Test fun widgetUsesDisplayedOrderOnlyDuringAPendingStoreTrip() {
        val list = shop("101")
        trip(list)
        closeTrip()
        trip(list)
        val displayed = repo.aisleOrder(list.id)
        assertFalse(displayed.available)
        var finished = 0
        repo.onAisleTripFinished = { finished++ }
        millis += 3 * 24 * 60 * 60_000L
        val row = repo.createListItem(list.id, "Sýr")
        repo.setItemChecked(list.id, row.id, true)
        assertEquals(1, finished)
        assertEquals(2L, repo.aisleOrder(list.id).sessions)
        val remaining = listOf("Čaj", "Máslo").map { repo.createListItem(list.id, it) }
        val saved = displayed.encode()
        val pinned = repo.aisleOrder(list.id) { AisleOrder.decode(saved) }
        assertEquals(remaining, pinned.sorted(remaining))
        val fresh = repo.aisleOrder(list.id)
        assertEquals(remaining.reversed(), AisleOrder.decode(fresh.encode())!!.sorted(remaining))
        assertEquals(remaining.reversed(), repo.aisleOrder(list.id) { AisleOrder.decode("broken") }.sorted(remaining))
        val template = repo.saveAsTemplate(list, "Víkend") { _, _ -> null }
        assertFalse(repo.aisleOrder(template.id).available)
        closeTrip()
        assertEquals(1, finished) // Exactly 45 minutes since the single tap.
        millis++
        assertTrue(repo.aisleOrder(list.id) { displayed }.available)
        assertEquals(2, finished)
        trip(list)
        assertFailsWith<IllegalStateException> {
            repo.listTransaction<Unit> {
                repo.setArchived(list, true)
                error("rollback")
            }
        }
        assertEquals(2, finished)
        repo.setArchived(list, true)
        assertEquals(3, finished)
    }

    @Test fun undoBridgesTripForStoreAndBranchWithoutAddingARank() {
        val list = shop("101")
        val start = millis
        fun checkAt(name: String, minute: Int) = repo.createListItem(list.id, name).also {
            millis = start + minute * 60_000L
            assertTrue(repo.setItemChecked(list.id, it.id, true))
        }
        checkAt("A", 0)
        checkAt("B", 2)
        val x = checkAt("X", 32)
        millis = start + 34 * 60_000L
        assertTrue(repo.setItemChecked(list.id, x.id, false))
        checkAt("C", 58)
        // Keep the bridging undo on this list. A second list supplies the trailing activity.
        val other = shop("101")
        val y = repo.createListItem(other.id, "Y")
        assertTrue(repo.setItemChecked(other.id, y.id, true))
        val lastItem = millis
        millis += 2 * 60_000L
        assertTrue(repo.setItemChecked(other.id, y.id, false))
        val lastActivity = millis
        millis++
        closeTrip()
        for (scope in listOf(list.storeId.toString(), "kaufland/101")) {
            assertEquals(1L, count("aisleScope WHERE scope = '$scope' AND sessions = 1 AND lastAt = $lastActivity"))
            assertEquals(3L, count("aisleRank WHERE scope = '$scope' AND seenAt = $lastItem"))
            for ((key, rank) in listOf("n:a" to 0.0, "n:b" to 0.5, "n:c" to 1.0)) {
                assertEquals(1L, count("aisleRank WHERE scope = '$scope' AND key = '$key' AND rank = $rank"))
            }
            assertEquals(3L, count("aisleRank WHERE scope = '$scope'"))
        }
        // A genuine pause longer than 45 minutes starts another visit.
        trip(list, listOf("A", "B", "C"))
        closeTrip()
        assertEquals(2L, repo.aisleOrder(list.id).sessions)
    }

    @Test fun genuineBranchGapWithoutUndoStillSplitsVisits() {
        val north = shop("101")
        val south = shop("102")
        val start = millis
        trip(north)
        millis = start + 33 * 60_000L
        assertTrue(repo.setItemChecked(south.id, repo.createListItem(south.id, "X").id, true))
        millis = start + 61 * 60_000L
        trip(north)
        closeTrip()
        assertEquals(2L, repo.aisleOrder(north.id).sessions)
        assertEquals(1L, repo.aisleOrder(south.id).sessions)
        assertEquals(0L, count("aisleScope WHERE scope = 'kaufland/102'"))
    }

    @Test fun undoingFirstCheckKeepsWidgetOrderUntilLastActivityExpires() {
        val store = shop("101")
        trip(store)
        closeTrip()
        trip(store)
        val rows = listOf("Čaj", "Máslo", "Sýr").map { repo.createListItem(store.id, it) }
        val saved = repo.aisleOrder(store.id).encode()
        millis += 3 * 24 * 60 * 60_000L
        assertTrue(repo.setItemChecked(store.id, rows.first().id, true))
        millis += 60_000
        assertTrue(repo.setItemChecked(store.id, rows.first().id, false))
        // Recreate the repository, as when a widget wakes a new process.
        val reopened = ShoppingRepository(driver, clock)
        fun widgetRows() = reopened.aisleOrder(store.id) { AisleOrder.decode(saved) }.sorted(rows)
        assertEquals(rows, widgetRows())
        millis += 45 * 60_000
        assertEquals(rows, widgetRows())
        millis++
        assertEquals(rows.reversed(), widgetRows())
        assertEquals(2L, reopened.aisleOrder(store.id).sessions)
    }

    @Test fun archivingAnotherParticipatingListKeepsWidgetAndLearnsBothListsTogether() {
        val first = shop("101")
        val second = shop("101")
        trip(first)
        closeTrip()
        trip(first)
        val saved = repo.aisleOrder(second.id).encode()
        millis += 3 * 24 * 60 * 60_000L
        fun check(list: ShoppingList, name: String) {
            assertTrue(repo.setItemChecked(list.id, repo.createListItem(list.id, name).id, true))
            millis += 60_000
        }
        check(second, "Sýr")
        check(first, "Máslo")
        val rows = listOf("Čaj", "Máslo", "Sýr").map { repo.createListItem(second.id, it) }
        var finished = 0
        repo.onAisleTripFinished = { finished++ }
        repo.setArchived(first, true)
        assertEquals(rows, repo.aisleOrder(second.id) { AisleOrder.decode(saved) }.sorted(rows))
        assertEquals(0, finished)
        check(second, "Čaj")
        val archived = repo.setArchived(second, true)
        assertEquals(1, finished)
        repo.setArchived(archived, false)
        val order = repo.aisleOrder(second.id) { AisleOrder.decode(saved) }
        assertEquals(3L, order.sessions)
        assertEquals(rows.reversed(), order.sorted(rows))
    }

    @Test fun interleavedListsLearnOneChronologicalTripAcrossAStore() {
        val first = shop("101")
        val second = shop("101")
        fun check(list: ShoppingList, name: String) {
            repo.setItemChecked(list.id, repo.createListItem(list.id, name).id, true)
            millis += 60_000
        }
        // Neither list alone qualifies. Together the three checks span two minutes.
        check(second, "Sýr")
        check(first, "Máslo")
        check(second, "Čaj")
        closeTrip()
        assertEquals(1L, repo.aisleOrder(first.id).sessions)
        // Both lists independently qualify during the next visit.
        for (name in listOf("Sýr", "Máslo", "Čaj")) {
            check(first, name)
            check(second, name)
        }
        closeTrip()
        val order = repo.aisleOrder(second.id)
        assertEquals(2L, order.sessions)
        val rows = listOf("Čaj", "Máslo", "Sýr").map { repo.createListItem(second.id, it) }
        val before = repo.itemsForList(second.id)
        val sorted = order.sorted(rows)
        assertEquals(rows.reversed(), sorted)
        val text = assertIs<TextExport.Ready>(exportText(second.name, sorted, false))
        val qr = assertIs<QrExport.Ready>(encodeListQr(second.name, sorted))
        val expected = rows.map { it.text }
        assertEquals(expected, assertIs<TextImport.Ready>(importText(text.text)).preview.items.map { it.text })
        assertEquals(expected, assertIs<QrImport.Ready>(decodeListQr(qr.payload)).preview.items.map { it.text })
        assertEquals(before, repo.itemsForList(second.id)) // includes position and revision
    }

    @Test fun archivedListAndAnotherListInSameTimeWindowCountOnce() {
        val first = shop("101")
        val second = shop("101")
        trip(first)
        repo.setArchived(first, true)
        trip(second)
        closeTrip()
        assertEquals(1L, repo.aisleOrder(second.id).sessions)
        trip(second)
        closeTrip()
        assertEquals(2L, repo.aisleOrder(second.id).sessions)
    }

    @Test fun undoNoiseClockAndNonStoreLists() {
        val store = shop("101")
        val a = repo.createListItem(store.id, "A")
        assertTrue(repo.setItemChecked(store.id, a.id, true))
        assertFalse(repo.setItemChecked(store.id, a.id, true))
        assertTrue(repo.setItemChecked(store.id, a.id, false))
        assertEquals(0L, count("aisleCheck WHERE itemId != ''"))
        trip(list)
        trip(repo.createShoppingList("Den", ListKind.DAY, date = "2026-12-11"))
        assertEquals(0L, count("aisleCheck WHERE itemId != ''"))
        val second = shop("101")
        val third = shop("101")
        for ((target, name) in listOf(second to "A", third to "B", second to "C")) {
            assertTrue(repo.setItemChecked(target.id, repo.createListItem(target.id, name).id, true))
        }
        val otherStore = repo.createStore("Jiný", 0)
        repo.editShoppingList(store.id) { it.copy(storeId = otherStore.id) }
        // Moving the list with only an undo marker must keep both other lists' pending checks.
        assertEquals(3L, count("aisleCheck WHERE itemId != ''"))
        millis++
        closeTrip()
        assertEquals(0L, count("aisleCheck"))
        assertEquals(0L, count("aisleScope"))
        trip(store)
        millis -= 100_000
        // Clock rolled behind the third check. A new check starts the next trip.
        repo.setItemChecked(store.id, a.id, true)
        assertEquals(1L, count("aisleCheck"))
        assertEquals(1L, repo.aisleOrder(store.id).sessions)
        millis += 45 * 60_000 + 1
        repo.setItemChecked(store.id, repo.createListItem(store.id, "D").id, true)
        assertEquals(1L, count("aisleCheck"))
        assertEquals(1L, repo.aisleOrder(store.id).sessions)
    }

    @Test fun bothRestoreModesKeepLearnedRanksDiscardPendingAndRollbackWithFiles() {
        val store = shop("101")
        trip(store)
        closeTrip()
        trip(store)
        closeTrip()
        for (replace in listOf(false, true)) {
            trip(store)
            val snapshot = repo.snapshot()
            assertFalse("aisle" in snapshot.encode())
            val plan = repo.preview(snapshot, replace)
            assertFailsWith<IllegalStateException> { repo.restore(plan, "broken", replace) { error("files") } }
            assertEquals(3L, count("aisleCheck"))
            repo.restore(plan, "ok", replace) {}
            assertEquals(0L, count("aisleCheck"))
            assertEquals(2L, repo.aisleOrder(store.id).sessions)
            assertTrue(count("aisleRank")!! > 0)
        }
    }

    @Test fun eachScopeKeepsTwoThousandMostRecentlySeenKeys() {
        val store = shop("101")
        val id = requireNotNull(store.storeId)
        driver.execute(null, "INSERT INTO aisleRank VALUES ('other','old',0,1,1)", 0)
        for (i in 1..2000) {
            driver.execute(null, "INSERT INTO aisleRank VALUES ('$id','old$i',0,1,$i)", 0)
        }
        millis = -180_000 // The preceding 2,000 keys have timestamps in the future.
        trip(store)
        closeTrip()
        fun keys(scope: String) = driver.executeQuery(null, "SELECT key FROM aisleRank WHERE scope = ?", { cursor ->
            val names = mutableSetOf<String>()
            while (cursor.next().value) names.add(requireNotNull(cursor.getString(0)))
            QueryResult.Value(names)
        }, 1) { bindString(0, scope) }.value
        val learned = keys(id.toString())
        assertEquals(2000, learned.size)
        assertFalse("old1" in learned)
        assertTrue("old2000" in learned && "n:syr" in learned)
        assertEquals(setOf("old"), keys("other"))
    }

    @Test fun archiveAndDeletionCloseTripsAndResetsCleanTheRightScope() {
        val a = shop("101")
        val otherStore = repo.createStore("Jiný", 0)
        val other = repo.createShoppingList("Jiný", ListKind.STORE, otherStore.id)
        trip(a)
        val archived = repo.setArchived(a, true)
        assertEquals(0L, count("aisleCheck"))
        val reopened = repo.setArchived(archived, false)
        trip(other)
        closeTrip()
        trip(a)
        repo.resetAisleOrder(requireNotNull(a.storeId))
        assertEquals(0L, count("aisleCheck"))
        assertEquals(0L, repo.aisleOrder(reopened.id).sessions)
        assertEquals(1L, repo.aisleOrder(other.id).sessions)
        trip(a)
        repo.deleteShoppingList(a.id)
        assertEquals(3L, count("aisleScope")) // other shop, store and branch of a
        repo.deleteStore(requireNotNull(a.storeId))
        assertEquals(1L, count("aisleScope"))
        trip(other)
        repo.resetAllAisleOrders()
        for (table in listOf("aisleScope", "aisleRank", "aisleCheck")) assertEquals(0L, count(table))
    }
}
