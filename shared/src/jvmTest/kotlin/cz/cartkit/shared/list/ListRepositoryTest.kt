package cz.cartkit.shared.list

import app.cash.sqldelight.db.QueryResult
import cz.cartkit.shared.*
import cz.cartkit.shared.backup.*
import cz.cartkit.shared.model.ListItem
import kotlin.test.*
import kotlin.uuid.Uuid
import org.testng.annotations.DataProvider
import org.testng.annotations.Test

class ListRepositoryTest : ListDb() {
    private fun item(text: String = "Čaj") = repo.createListItem(list.id, text)
    private fun checkInvariant() {
        val count = driver.executeQuery(null,
            "SELECT count(*) FROM listItem i JOIN shoppingList l ON l.id=i.listId WHERE i.deletedAt IS NULL AND l.deletedAt IS NOT NULL",
            { cursor -> cursor.next(); QueryResult.Value(cursor.getLong(0)) }, 0).value
        assertEquals(0L, count)
        repo.snapshot().validate()
    }

    @Test fun rapidAddsReuseDeletedTailPosition() {
        val rows = listOf(item("a"), item("b"), item("c"))
        assertEquals(rows, repo.itemsForList(list.id))
        repo.deleteListItem(rows.last().id)
        assertEquals(2L, item("d").position)
    }

    @Test fun undoReclaimsPositionBeforeNewItems() {
        val first = item("a")
        val second = item("b")
        val dead = requireNotNull(repo.deleteListItem(second.id))
        val third = item("c")
        val fourth = item("d")
        assertEquals(dead.position, third.position)
        assertEquals(UndoResult.RESTORED, repo.undoDelete(dead) { true })
        val rows = repo.itemsForList(list.id)
        assertEquals(listOf(first.id, second.id, third.id, fourth.id), rows.map { it.id })
        assertEquals(listOf(0L, 1L, 2L, 3L), rows.map { it.position })
        assertEquals(first, rows.first())
        assertEquals(third.rev + 1, rows[2].rev)
        assertEquals(fourth.rev + 1, rows[3].rev)
    }

    @Test fun undoAtPositionLimitKeepsBothItemsInRange() {
        val older = item("b")
        val newer = item("c")
        val limit = 1L shl 31
        val dead = older.copy(position = limit, deletedAt = millis)
        val active = newer.copy(position = limit)
        val before = repo.snapshot().copy(items = listOf(dead, active))
        repo.restore(repo.preview(before, true), "edge", true) { }
        assertEquals(UndoResult.RESTORED, repo.undoDelete(dead) { true })
        assertEquals(listOf(limit - 1, limit), repo.itemsForList(list.id).map { it.position })
        assertEquals(active, repo.listItem(active.id))
        repo.snapshot().validate(millis)
    }

    @Test fun undoRestoresBeforeNewItemsWhenANeighborCannotAdvanceItsRevision() {
        val dead = requireNotNull(repo.deleteListItem(item("a").id))
        val next = item("b")
        val exhausted = item("c").copy(rev = 1L shl 53)
        val incoming = repo.snapshot().let { data ->
            data.copy(items = data.items.map { if (it.id == exhausted.id) exhausted else it })
        }
        repo.restore(repo.preview(incoming, true), "edge", true) { }
        assertEquals(UndoResult.RESTORED, repo.undoDelete(dead) { true })
        val rows = repo.itemsForList(list.id)
        assertEquals(listOf(dead.id, next.id, exhausted.id), rows.map { it.id })
        assertEquals(-1L, rows.first().position)
        assertEquals(listOf(next, exhausted), rows.drop(1))
    }

    @DataProvider(name = "immovableNeighbor")
    fun immovableNeighbors() = arrayOf(arrayOf(0L, -1L), arrayOf(-MAX_POSITION, -MAX_POSITION + 1))

    @Test(dataProvider = "immovableNeighbor") fun undoRestoresNextToImmovableNeighbor(position: Long, expected: Long) {
        val older = item("a")
        val neighbor = item("b").copy(position = position, rev = MAX_REV)
        val data = repo.snapshot().copy(items = listOf(older.copy(position = position), neighbor))
        repo.restore(repo.preview(data, true), "edge", true) { }
        val dead = requireNotNull(repo.deleteListItem(older.id))
        assertEquals(UndoResult.RESTORED, repo.undoDelete(dead) { true })
        assertEquals(neighbor, repo.listItem(neighbor.id))
        assertEquals(expected, repo.listItem(dead.id)?.position)
    }

    @Test fun undoRollsBackShiftsWhenTheTombstoneItselfCannotAdvance() {
        val dead = requireNotNull(repo.deleteListItem(item("a").id)).copy(rev = MAX_REV)
        val neighbor = item("b")
        val data = repo.snapshot().copy(items = listOf(dead, neighbor))
        repo.restore(repo.preview(data, true), "edge", true) { }
        val before = repo.snapshot()
        assertEquals(ImportIssue.SYNC_RANGE, assertFailsWith<ImportFailure> { repo.undoDelete(dead) { true } }.issue)
        assertEquals(before, repo.snapshot())
    }

    @Test fun moveIgnoresTombstonesAndReleasesSourcePosition() {
        val target = repo.createShoppingList("Další")
        repo.deleteListItem(repo.createListItem(target.id, "Sůl").id)
        item("První")
        val moved = item("Druhá")
        assertEquals(0L, repo.moveItem(moved, target.id).position)
        assertEquals(moved.position, item("Třetí").position)
        checkInvariant()
    }

    @Test fun repeatedCheckHasNoRevision() {
        val row = item()
        assertTrue(repo.setItemChecked(list.id, row.id, true))
        val checked = repo.itemsForList(list.id).single()
        assertEquals(row.rev + 1, checked.rev)
        assertTrue(checked.updatedAt > row.updatedAt)
        assertFalse(repo.setItemChecked(list.id, row.id, true))
        assertEquals(checked, repo.itemsForList(list.id).single())
    }

    @Test fun invalidCheckIsIgnored() {
        val row = item()
        assertFalse(repo.setItemChecked(Uuid.random(), row.id, true))
        val archived = repo.setArchived(list, true)
        assertFalse(repo.setItemChecked(list.id, row.id, true))
        assertEquals(row, repo.itemsForList(list.id).single())
        repo.setArchived(archived, false)
        val dead = repo.deleteListItem(row.id)
        assertFalse(repo.setItemChecked(list.id, row.id, true))
        repo.deleteShoppingList(list.id)
        assertFalse(repo.setItemChecked(list.id, row.id, true))
        assertEquals(dead, repo.listItems(true).single())
        checkInvariant()
    }

    @Test fun undoCreatesExactlyOneRevision() {
        val first = item()
        val second = item("Šťáva")
        val dead = repo.deleteListItem(first.id)!!
        assertEquals(UndoResult.RESTORED, repo.undoDelete(dead) { error("no photo") })
        val restored = repo.itemsForList(list.id).first()
        assertEquals(first.copy(rev = dead.rev + 1, updatedAt = dead.updatedAt + 1), restored)
        assertEquals(listOf(restored, second), repo.itemsForList(list.id))
        assertEquals(UndoResult.UNAVAILABLE, repo.undoDelete(dead) { true })
    }

    @Test fun undoSurvivesSnapshotAfterClockMovesBack() {
        val original = item()
        val dead = requireNotNull(repo.deleteListItem(original.id))
        millis -= 1000
        assertEquals(dead.copy(deletedAt = millis), repo.snapshot().items.single())
        assertEquals(UndoResult.RESTORED, repo.undoDelete(dead) { true })
        assertEquals(original.copy(rev = dead.rev + 1, updatedAt = dead.updatedAt + 1), repo.listItem(dead.id))
    }

    @DataProvider(name = "checkedSection")
    fun checkedSections() = arrayOf(arrayOf(false), arrayOf(true))

    @Test(dataProvider = "checkedSection") fun undoOnlyShiftsCollidingItemsInItsSection(checked: Boolean) {
        val original = item("a").copy(checked = checked)
        val neighbor = item("b").copy(checked = checked, position = original.position)
        val otherSection = item("c").copy(checked = !checked, position = original.position, rev = MAX_REV - 1)
        val beyondGap = item("d").copy(checked = checked, position = original.position + 2)
        val data = repo.snapshot().copy(items = listOf(original, neighbor, otherSection, beyondGap))
        repo.restore(repo.preview(data, true), "sections", true) { }
        val dead = requireNotNull(repo.deleteListItem(original.id))
        assertEquals(UndoResult.RESTORED, repo.undoDelete(dead) { true })
        assertEquals(original.position, repo.listItem(original.id)?.position)
        assertEquals(original.position + 1, repo.listItem(neighbor.id)?.position)
        assertEquals(beyondGap, repo.listItem(beyondGap.id))
        assertEquals(otherSection, repo.listItem(otherSection.id))
        assertTrue(repo.setItemChecked(list.id, otherSection.id, checked))
    }

    @Test fun deletedParentBlocksUndoAndPreservesEarlierTombstone() {
        val dead = repo.deleteListItem(item().id)!!
        val active = item("Sůl")
        repo.deleteShoppingList(list.id)
        assertEquals(UndoResult.UNAVAILABLE, repo.undoDelete(dead) { true })
        val rows = repo.listItems(true)
        assertEquals(dead, rows.single { it.id == dead.id })
        assertEquals(active.rev + 1, rows.single { it.id == active.id }.rev)
        checkInvariant()
    }

    @Test fun archivedParentBlocksUndo() {
        val dead = repo.deleteListItem(item().id)!!
        repo.setArchived(list, true)
        assertEquals(UndoResult.UNAVAILABLE, repo.undoDelete(dead) { true })
        assertEquals(dead, repo.listItems(true).single())
    }

    @Test fun changedTombstoneBlocksUndo() {
        val dead = repo.deleteListItem(item().id)!!
        val updated = dead.copy(updatedAt = dead.updatedAt + 2, rev = dead.rev + 1)
        repo.restore(repo.preview(repo.snapshot().copy(items = listOf(updated)), false), "merged") {}
        assertEquals(UndoResult.UNAVAILABLE, repo.undoDelete(dead) { true })
        assertEquals(updated, repo.listItems(true).single())
    }

    @Test fun undoClearsMissingPairInSameRevision() {
        val photo = ItemPhoto("image", "thumb", "ab".repeat(32), PhotoSource.CAMERA)
        val row = repo.createListItem(list.id, "Sůl") { it.withPhoto(photo) }
        val dead = repo.deleteListItem(row.id)!!
        assertEquals(UndoResult.RESTORED_WITHOUT_PHOTO, repo.undoDelete(dead) { false })
        assertEquals(row.withPhoto(null).copy(rev = dead.rev + 1, updatedAt = dead.updatedAt + 1),
            repo.itemsForList(list.id).single())
    }

    @Test fun draftsCannotOverwriteRestoreWithIdenticalRevision() {
        val row = item()
        val updated = row.copy(note = "obnoveno", updatedAt = row.updatedAt + 1)
        val renamed = list.copy(name = "Obnoveno", updatedAt = list.updatedAt + 1)
        repo.restore(repo.preview(DataSnapshot(lists = listOf(renamed), items = listOf(updated)), false), "merge") {}
        assertFailsWith<StaleListDraft> { repo.editListItem(row.id, row) { it.copy(note = "stará") } }
        assertFailsWith<StaleListDraft> { repo.editShoppingList(list.id, list) { it.copy(name = "Starý") } }
        assertEquals(updated, repo.itemsForList(list.id).single())
        assertEquals(renamed, repo.shoppingLists().single())
    }

    @Test fun rejectsInvalidTextAndUnavailableMoveTargetAtomically() {
        val row = item()
        val target = repo.createShoppingList("Jiný")
        repo.setArchived(target, true)
        for (text in listOf("  ", "x".repeat(1025))) {
            assertFailsWith<IllegalArgumentException> { repo.editListItem(row.id) { it.copy(text = text) } }
            assertFailsWith<IllegalArgumentException> { item(text) }
        }
        assertFailsWith<IllegalArgumentException> { repo.moveItem(row, target.id) }
        repo.deleteShoppingList(target.id)
        assertFailsWith<IllegalArgumentException> { repo.moveItem(row, target.id) }
        assertEquals(row, repo.listItems(true).single())
        checkInvariant()
    }

    @Test fun archiveOnlyChangesFlagAndSyncFields() {
        val row = item()
        val archived = repo.setArchived(list, true)
        assertEquals(list.copy(archived = true, updatedAt = list.updatedAt + 1, rev = list.rev + 1), archived)
        assertFailsWith<IllegalArgumentException> { repo.editListItem(row.id) { it.copy(note = "změna") } }
        assertFailsWith<IllegalArgumentException> { repo.deleteListItem(row.id) }
        val restored = repo.setArchived(archived, false)
        assertEquals(list.copy(updatedAt = archived.updatedAt + 1, rev = archived.rev + 1), restored)
        assertEquals(row, repo.listItems().single())
    }

    @Test fun reuseIsTransactionalAndClearsSourceReferences() {
        val row = repo.createListItem(list.id, "Mléko", ItemSource.FLYER_ITEM) {
            it.copy(flyerId = "letak", flyerPage = 2, checked = true, quantity = "2", category = "Jídlo")
        }
        val earlier = item("Chléb")
        repo.deleteListItem(item("Sůl").id)
        val archived = repo.setArchived(list, true)
        val before = repo.itemsForList(list.id)
        val copy = repo.reuseList(archived, "Znovu", null) { _, _ -> error("no photos") }
        val rows = repo.itemsForList(copy.id)
        assertEquals(listOf(row.text, earlier.text), rows.map { it.text })
        assertTrue(rows.all { !it.checked && it.source == ItemSource.MANUAL && it.flyerId == null && it.flyerPage == null })
        assertTrue(rows.none { it.id in before.map(ListItem::id) })
        assertEquals("2", rows.first().quantity)
        assertEquals(before, repo.itemsForList(list.id))
        repo.deleteShoppingList(list.id)
        assertFailsWith<StaleListDraft> { repo.reuseList(archived, "Jiný", null) { _, _ -> error("no photos") } }
        checkInvariant()
    }

    @DataProvider(name = "refs")
    fun refs(): Array<Array<Any>> {
        val valid = FlyerRef("leták", 1, 0.1, 0.2, 0.8, 0.9)
        return listOf(valid.copy(left = 0.8), valid.copy(top = 0.9), valid.copy(right = 1.1),
            valid.copy(top = null), valid.copy(flyerId = null), FlyerRef(null, null, null, null, null, null))
            .map { arrayOf<Any>(it) }.toTypedArray()
    }

    @Test(dataProvider = "refs") fun invalidFlyerRefRejectedBySnapshotAndRepository(ref: FlyerRef) {
        val row = item()
        val invalid = row.copy(source = ItemSource.FLYER_CROP).withFlyerRef(ref)
        assertFailsWith<IllegalArgumentException> { repo.editListItem(row.id) { invalid } }
        assertFailsWith<ImportFailure> { repo.snapshot().copy(items = listOf(invalid)).validate() }
        assertEquals(row, repo.listItems().single())
    }

    @Test fun validFlyerCoordinatesRoundTrip() {
        val row = repo.createListItem(list.id, "Sýr", ItemSource.FLYER_CROP) {
            it.withFlyerRef(FlyerRef("a", 0, 0.0, 0.2, 1.0, 0.8))
        }
        assertEquals(FlyerRef("a", 0, 0.0, 0.2, 1.0, 0.8), repo.itemsForList(list.id).single().flyerRef())
        assertEquals(row, repo.listItems().single())
        checkInvariant()
    }

    @Test fun storeListAndCardShareStore() {
        val shop = repo.createStoreList("Sobota", null, "testmarket", "U Lípy", 42)
        val card = repo.saveCard(Uuid.random(), null, null, "testmarket", "U Lípy", 42, "001", "NONE", "001", null) { it }
        assertEquals(shop.storeId, card.storeId)
        assertEquals(1, repo.stores().size)
    }

    @Test fun confirmedImportIsAtomicAndRequiresWritableTarget() {
        val preview = ListPreview(null, listOf(SharedItem("Sůl", "2", "ks", true)))
        val new = repo.importList(preview, null, "Importovaný seznam")
        val row = repo.itemsForList(new.id).single()
        assertTrue(row.checked)
        assertEquals("2", row.quantity)
        assertEquals("Importovaný seznam", new.name)
        val bad = preview.copy(items = preview.items + SharedItem(" "))
        for (target in listOf(null, list.id)) {
            val before = repo.snapshot()
            assertFailsWith<IllegalArgumentException> { repo.importList(bad, target, "A") }
            assertEquals(before, repo.snapshot())
        }
        repo.setArchived(list, true)
        assertFailsWith<IllegalArgumentException> { repo.importList(preview, list.id, "A") }
        repo.deleteShoppingList(list.id)
        assertFailsWith<IllegalArgumentException> { repo.importList(preview, list.id, "A") }
        checkInvariant()
    }

    @Test fun retentionKeepsParentWhenChildIsTooRecent() {
        val row = item()
        val dead = list.copy(deletedAt = 10)
        val younger = dead.copy(id = Uuid.random())
        val recent = row.copy(id = Uuid.random(), listId = younger.id, deletedAt = 51)
        val snapshot = DataSnapshot(lists = listOf(dead, younger), items = listOf(row.copy(deletedAt = 50), recent))
        assertEquals(RetentionPlan(listOf(row.id), listOf(dead.id)), planTombstoneRetention(snapshot, 100, 50))
    }
}
