package cz.cartkit.shared.list

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import cz.cartkit.shared.ShoppingRepository
import cz.cartkit.shared.ItemSource
import cz.cartkit.shared.ListKind
import cz.cartkit.shared.PhotoSource
import cz.cartkit.shared.backup.ImportFailure
import cz.cartkit.shared.backup.MAX_POSITION
import cz.cartkit.shared.backup.MAX_REV
import kotlin.test.*
import kotlin.uuid.Uuid
import org.testng.annotations.Test

class ListAddAndArchiveTest : ListDb() {
    @Test fun onlyLiveRemainingNamesBlockInsertion() {
        val existing = repo.createListItem(list.id, "Žluté  jablko")
        val key = "ZLUTE jablko"
        assertFailsWith<DuplicateListItem> { repo.addListItem(list.id, key, false) }
        assertEquals(listOf(existing), repo.itemsForList(list.id))
        val forced = repo.addListItem(list.id, key, true)
        assertEquals(ItemAddition(list.id, list.name, true), forced.addition)
        repo.setItemChecked(list.id, existing.id, true)
        repo.deleteListItem(forced.item.id)
        val accepted = repo.addListItem(list.id, key, false)
        assertEquals(ItemAddition(list.id, list.name, false), accepted.addition)
        assertEquals(2, repo.itemsForList(list.id).size)
    }

    @Test fun previewCountsAndCommitUseCurrentTargetAndOnlyAcceptedUncheckedKeys() {
        val other = repo.createShoppingList("Další")
        val milk = repo.createListItem(list.id, "Mléko")
        val preview = ListPreview(null, listOf(SharedItem("mleko"), SharedItem("Čaj", checked = true),
            SharedItem("čaj"), SharedItem("ČAJ"), SharedItem("Med")), skipped = 7)
        assertEquals(2, repo.importMatches(preview, list.id))
        assertEquals(1, repo.importMatches(preview, other.id))
        assertEquals(1, repo.importMatches(preview, null))
        repo.createListItem(list.id, "med")
        repo.importList(preview, list.id, "X")
        val rows = repo.itemsForList(list.id)
        assertEquals(milk, rows.first())
        assertEquals(listOf("Mléko", "med", "čaj", "Čaj"), rows.map { it.text })
        assertEquals(listOf(false, false, false, true), rows.map { it.checked })
        repo.importList(preview, other.id, "X", skipMatches = false)
        assertEquals(preview.items.map { it.text to it.checked },
            repo.itemsForList(other.id).sortedBy { it.position }.map { it.text to it.checked })
    }

    @Test fun skippingEntireImportDoesNotRepositionOrAdvanceVersions() {
        val old = repo.createListItem(list.id, "Mléko") { it.copy(quantity = "2") }
        driver.execute(null, "UPDATE listItem SET position = ? WHERE id = ?", 2) {
            bindLong(0, MAX_POSITION)
            bindString(1, old.id.toString())
        }
        val snapshot = repo.snapshot()
        repo.importList(ListPreview(null, listOf(SharedItem("MLEKO", "3"))), list.id, "X")
        assertEquals(snapshot, repo.snapshot())
    }

    @Test fun archiveRechecksRemainingAndMovesExactRowsBeforeClosing() {
        val shop = repo.createStore("U Lípy", 42)
        val source = repo.createShoppingList("Dnes", ListKind.STORE, shop.id, budgetMinor = 10000)
        val checked = repo.createListItem(source.id, "Chléb") { it.copy(checked = true) }
        assertEquals(0L, repo.remainingItemCount(source.id))
        val offer = repo.createListItem(source.id, "Čaj", ItemSource.FLYER_CROP) {
            val photo = "items/${it.id}/item-${Uuid.random()}.jpg"
            it.withPhoto(ItemPhoto(photo, photo.removeSuffix(".jpg") + "-thumb.jpg", "a".repeat(64), PhotoSource.FLYER))
                .copy(quantity = "2", unit = "ks", offerPriceMinor = 2450, offerValidTo = "2026-12-24",
                    flyerId = "zimni", flyerPage = 2, flyerChainId = "lidl",
                    cropLeft = .1, cropTop = .2, cropRight = .3, cropBottom = .4)
        }
        assertFalse(repo.archiveList(source))
        assertEquals(source, repo.shoppingList(source.id))
        val existing = repo.createListItem(list.id, offer.text)
        assertFailsWith<IllegalArgumentException> { repo.archiveList(source, ArchiveChoice.Move(source.id)) }
        assertTrue(repo.archiveList(source, ArchiveChoice.Move(list.id)))
        val moved = repo.itemsForList(list.id).single { it.id == offer.id }
        assertEquals(offer.copy(listId = list.id, position = existing.position + 1,
            rev = offer.rev + 1, updatedAt = moved.updatedAt), moved)
        assertTrue(moved.updatedAt > offer.updatedAt)
        assertEquals(listOf(checked), repo.itemsForList(source.id))
        assertEquals(existing, repo.listItem(existing.id))
        val archived = requireNotNull(repo.shoppingList(source.id))
        assertTrue(archived.archived)
        assertEquals(source.budgetMinor, archived.budgetMinor)
        assertEquals(list, repo.shoppingList(list.id))
    }

    @Test fun archiveCreatesDayAndStoreTargetsWithOriginalScope() {
        val shop = repo.createStore("U Lípy", 42)
        val day = repo.createShoppingList("Pátek", ListKind.DAY, date = "2026-12-18", budgetMinor = 18000)
        val store = repo.createShoppingList("U Lípy", ListKind.STORE, storeId = shop.id)
        for (source in listOf(day, store)) {
            val item = repo.createListItem(source.id, "Med")
            val name = "Příště ${source.name}"
            assertTrue(repo.archiveList(source, ArchiveChoice.Create(name)))
            val target = repo.shoppingLists().single { it.name == name }
            assertEquals(source.kind, target.kind)
            assertEquals(source.storeId, target.storeId)
            assertEquals(source.date, target.date)
            assertNull(target.budgetMinor)
            assertEquals(item.id, repo.itemsForList(target.id).single().id)
            assertTrue(repo.shoppingList(source.id)!!.archived)
        }
        assertTrue(repo.archiveList(list))
    }

    @Test fun exhaustedSecondItemRollsBackNewTargetAndFirstMove() {
        repo.createListItem(list.id, "První")
        val last = repo.createListItem(list.id, "Druhá")
        driver.execute(null, "UPDATE listItem SET rev = ? WHERE id = ?", 2) {
            bindLong(0, MAX_REV)
            bindString(1, last.id.toString())
        }
        val before = repo.snapshot()
        assertFailsWith<ImportFailure> { repo.archiveList(list, ArchiveChoice.Create("Další")) }
        assertEquals(before, repo.snapshot())
    }
    @Test fun archiveReservesOneContiguousRangeBeforeMovingRows() {
        val target = repo.createShoppingList("Další nákup")
        val existing = repo.createListItem(target.id, "Původní")
        val rows = List(12) { repo.createListItem(list.id, "Položka $it") }
        driver.execute(null, "UPDATE listItem SET position = ? WHERE id = ?", 2) {
            bindLong(0, MAX_POSITION - 1)
            bindString(1, existing.id.toString())
        }

        var lastPositionReads = 0
        val counted = object : SqlDriver by driver {
            override fun <R> executeQuery(identifier: Int?, sql: String, mapper: (SqlCursor) -> QueryResult<R>,
                                          parameters: Int, binders: (SqlPreparedStatement.() -> Unit)?): QueryResult<R> {
                if (sql.contains("ORDER BY position DESC LIMIT 1", ignoreCase = true)) lastPositionReads++
                return driver.executeQuery(identifier, sql, mapper, parameters, binders)
            }
        }
        val measured = ShoppingRepository(counted, clock)
        assertTrue(measured.archiveList(list, ArchiveChoice.Move(target.id)))
        assertEquals(1, lastPositionReads)
        val destination = repo.itemsForList(target.id)
        assertEquals(listOf(existing.id) + rows.map { it.id }, destination.map { it.id })
        assertEquals((0L..rows.size.toLong()).toList(), destination.map { it.position })
        assertEquals(rows.map { it.rev + 1 }, destination.drop(1).map { it.rev })

        val empty = repo.createShoppingList("Prázdný")
        assertTrue(measured.archiveList(empty, ArchiveChoice.Move(target.id)))
        assertEquals(1, lastPositionReads)
        assertEquals(destination, repo.itemsForList(target.id))
    }

    @Test fun archiveRollsBackIfNextSourceVersionChangesDuringMove() {
        val target = repo.createShoppingList("Další")
        val first = repo.createListItem(list.id, "První")
        val second = repo.createListItem(list.id, "Druhá")
        val before = repo.snapshot()
        driver.execute(null, """
            CREATE TEMP TRIGGER change_next AFTER UPDATE OF listId ON listItem
            WHEN NEW.id = '${first.id}' BEGIN
                UPDATE listItem SET rev = rev + 1 WHERE id = '${second.id}';
            END
        """.trimIndent(), 0)
        assertFailsWith<StaleListDraft> { repo.archiveList(list, ArchiveChoice.Move(target.id)) }
        assertEquals(before, repo.snapshot())
    }

}
