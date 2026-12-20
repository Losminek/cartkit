package cz.cartkit.shared.backup

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import cz.cartkit.shared.*
import cz.cartkit.shared.card.*
import cz.cartkit.shared.db.NakupyDatabase
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import java.time.ZoneId
import java.util.Properties
import java.util.zip.ZipFile
import javax.imageio.ImageIO
import kotlin.test.*
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.uuid.Uuid
import org.testng.annotations.Test
import org.testng.annotations.BeforeMethod
import org.testng.annotations.AfterMethod

internal object TestImages : TransferImages {
    fun image(file: File, type: String = "png") { check(ImageIO.write(BufferedImage(13, 9, BufferedImage.TYPE_INT_RGB), type, file)) }
    override fun inspect(file: File, maxEdge: Int) {
        ImageIO.createImageInputStream(file).use { input ->
            val reader = ImageIO.getImageReaders(input).asSequence().firstOrNull() ?: throw ImportFailure(ImportIssue.IMAGE)
            try {
                reader.input = input
                val w = reader.getWidth(0)
                val h = reader.getHeight(0)
                verify(w.toLong() * h <= ImportLimits.PIXELS && maxOf(w, h) <= maxEdge, ImportIssue.IMAGE)
            } finally { reader.dispose() }
        }
    }
    override fun prepare(source: File, image: File, thumbnail: File) {
        inspect(source, Int.MAX_VALUE)
        for (f in listOf(image, thumbnail)) ImageIO.write(ImageIO.read(source), "jpg", f)
    }
    override fun png(source: File, output: File) { ImageIO.write(ImageIO.read(source), "png", output) }
}

class TransferTest {
    private val clock = object : Clock { override fun now() = Instant.fromEpochMilliseconds(1_750_000_000_000) }
    private val backup = NativeZipFormat(TestImages, clock)
    private val catima = CatimaFormat(TestImages, clock, ZoneId.of("Europe/Prague"))
    private lateinit var dir: File
    private lateinit var root: File
    private lateinit var driver: JdbcSqliteDriver
    private lateinit var repo: ShoppingRepository
    private fun scratch() = Files.createTempDirectory(dir.toPath(), "stage-").toFile()
    @BeforeMethod fun setup() {
        dir = Files.createTempDirectory("nakupy-transfer-").toFile()
        root = scratch()
        driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties().apply { setProperty("foreign_keys", "true") })
        NakupyDatabase.Schema.create(driver)
        repo = ShoppingRepository(driver, clock)
    }
    @AfterMethod fun close() { driver.close(); dir.deleteRecursively() }

    @Test fun mergeKeepsNewestDuplicateExpressionAndVersionsTheLoser() {
        val older = repo.watch.createTerm("Máslo", listOf("lidl"))
        val local = repo.snapshot()
        val newer = older.copy(id = Uuid.random(), updatedAt = older.updatedAt + 1, text = "maslo")
        val remote = DataSnapshot(watchTerms = listOf(newer))
        val now = clock.now().toEpochMilliseconds()
        for ((left, right) in listOf(local to remote, remote to local)) {
            val plan = planRestore(left, right, false, now)
            assertEquals(newer, plan.after.watchTerms.single { it.deletedAt == null })
            val loser = plan.after.watchTerms.single { it.id == older.id }
            assertNotNull(loser.deletedAt)
            assertTrue(loser.updatedAt > older.updatedAt)
            assertEquals(older.rev + 1, loser.rev)
            assertEquals(older.id, plan.conflicts.single().id)
            assertEquals(plan.after, planRestore(plan.after, left, false, now).after)
        }
    }

    @Test fun sixtyMergedExpressionsLeaveValidReplacement() {
        repeat(30) { repo.watch.createTerm("lokální $it") }
        val local = repo.snapshot()
        val remote = local.copy(watchTerms = local.watchTerms.mapIndexed { i, term ->
            term.copy(id = Uuid.random(), text = "vzdálený $i")
        })
        val now = clock.now().toEpochMilliseconds()
        assertEquals(remote, planRestore(local, remote, true, now).after)
        val issue = assertFailsWith<ImportFailure> { planRestore(local, remote, false, now) }.issue
        assertEquals("WATCH_TERM_LIMIT", issue.name)
    }

    @Test fun exhaustedWatchRevisionRejectsBothWritesAtomically() {
        val term = repo.watch.createTerm("Máslo").copy(rev = MAX_REV)
        val incoming = DataSnapshot(watchTerms = listOf(term))
        repo.restore(repo.preview(incoming, true), "max-watch", true) {}
        assertEquals(ImportIssue.SYNC_RANGE, assertFailsWith<ImportFailure> { repo.watch.setTermEnabled(term.id, false) }.issue)
        assertEquals(ImportIssue.SYNC_RANGE, assertFailsWith<ImportFailure> { repo.watch.deleteTerm(term.id) }.issue)
        assertEquals(incoming, repo.snapshot())
        repo.snapshot().validate(clock.now().toEpochMilliseconds())
    }

    @Test fun fullPositionAndRevisionAllowAnotherItem() {
        val list = repo.createShoppingList("Nákup")
        val pinned = repo.createListItem(list.id, "Chléb").copy(position = MAX_POSITION, rev = MAX_REV)
        val data = repo.snapshot().copy(items = listOf(pinned))
        repo.restore(repo.preview(data, true), "max-item", true) {}
        val added = repo.createListItem(list.id, "Mléko")
        assertNotEquals(pinned.position, added.position)
        assertEquals(pinned, repo.snapshot().items.single { it.id == pinned.id })
        repo.snapshot().validate(clock.now().toEpochMilliseconds())
    }

    @Test fun fullPositionAndRevisionAllowAnotherCard() {
        val store = repo.createStore("U Lípy", 42)
        val pinned = repo.createCard(store.id, "001", "CODE_128", "001").copy(position = MAX_POSITION, rev = MAX_REV)
        val data = repo.snapshot().copy(cards = listOf(pinned))
        repo.restore(repo.preview(data, true), "max-card", true) {}
        val added = repo.saveCard(Uuid.random(), null, store.id, null, store.name, store.colorArgb, "002",
            "CODE_128", "002", store) { it }
        assertNotEquals(pinned.position, added.position)
        assertEquals(pinned, repo.snapshot().cards.single { it.id == pinned.id })
        repo.snapshot().validate(clock.now().toEpochMilliseconds())
    }

    @Test fun damagedCardPhotoThumbnailAndLogoAreOmittedIndependently() {
        val data = fixture()
        val card = data.cards.first { it.customImagePath != null }
        val front = requireNotNull(card.frontPhotoPath)
        val back = requireNotNull(card.backPhotoPath)
        val files = PhotoFiles(root)
        root.resolve(front).writeText("broken")
        files.thumbnail(root.resolve(back)).writeText("broken")
        val logo = logoKey(data.stores.mapNotNull { it.chainId }.single())
        root.resolve(logo).writeText("broken")
        val output = dir.resolve("cards.zip")
        val omitted = backup.export(data, root, scratch(), output, "test")
        val restored = backup.read(output, scratch())
        assertEquals(2, omitted)
        assertEquals(data.cards.map { if (it.id == card.id) it.copy(frontPhotoPath = null, backPhotoPath = null) else it },
            restored.snapshot.cards)
        assertTrue(requireNotNull(card.customImagePath) in restored.files)
        assertTrue(listOf(front, back, logo).none { it in restored.files })
    }

    @Test fun legacyDeletedWatchTextIsScrubbedOnDiskAndInExport() {
        val term = repo.watch.createTerm("Citlivý výraz")
        driver.execute(null, "UPDATE watchTerm SET deletedAt = updatedAt", 0)
        val old = repo.snapshot()
        val zip = dir.resolve("old.zip")
        backup.export(old, root, scratch(), zip, "test")
        val restored = backup.read(zip, scratch()).snapshot.watchTerms.single()
        assertNotEquals(term.text, restored.text)
        assertEquals(old.watchTerms.single().copy(text = restored.text), restored)
        repo.scrubTombstones(clock.now().toEpochMilliseconds())
        assertEquals(restored, repo.watch.terms(true).single())
        val invalidRows = listOf(listOf(restored.copy(deletedAt = null)), listOf(restored, restored),
            listOf(restored.copy(chains = "invalid")))
        for (rows in invalidRows) assertFailsWith<ImportFailure> { DataSnapshot(watchTerms = rows).validate() }
        val active = List(50) { term.copy(id = Uuid.random(), text = "výraz $it") }
        val deleted = List(51) { restored.copy(id = Uuid.random()) }
        DataSnapshot(watchTerms = active + deleted).validate()
    }

    @Test fun watchTermImportLimitsIncludeTombstones() {
        val term = repo.watch.createTerm("Máslo").copy(deletedAt = 2L)
        val rows = List(ImportLimits.ENTITIES + 1) { term.copy(id = Uuid.random()) }
        assertEquals(ImportIssue.LIMIT, assertFailsWith<ImportFailure> {
            DataSnapshot(watchTerms = rows).validate()
        }.issue)
        val data = dir.resolve("too-many-terms.json")
        data.writeText("""{"watchTerms":[""" + List(rows.size) { "{}" }.joinToString(",") + "]}")
        assertEquals(ImportIssue.LIMIT, assertFailsWith<ImportFailure> { data.jsonText() }.issue)
    }

    @Test fun watchTermsZipUsesSevenCountsAndValidatesBeforeRestore() {
        val zip = dir.resolve("watch.zip")
        backup.export(repo.snapshot(), root, scratch(), zip, "test")
        assertTrue(backup.read(zip, scratch()).snapshot.watchTerms.isEmpty())
        val term = repo.watch.createTerm("Máslo", listOf("lidl"))
        val dead = repo.watch.createTerm("Jacobs")
        repo.watch.deleteTerm(dead.id)
        val snapshot = repo.snapshot()
        backup.export(snapshot, root, scratch(), zip, "test")
        assertEquals(snapshot, backup.read(zip, scratch()).snapshot)
        val files = unpack(zip, scratch()) { true }
        assertEquals(setOf("data.json", "manifest.json"), files.keys)
        val dataFile = files.getValue("data.json")
        val originalData = dataFile.readText()
        assertFalse(dead.text in originalData)
        assertNotEquals(dead.text, repo.watch.terms(true).single { it.id == dead.id }.text)
        assertTrue(listOf("watchHit", "watchTermState", "watchChain", "watchBudget", "watchFlyer").none { it in originalData })
        val manifest = files.getValue("manifest.json")
        val originalManifest = manifest.readText()
        val counts = "[0,0,0,0,0,0,2]"
        assertTrue(counts in originalManifest)
        manifest.writeText(originalManifest.replace(counts, "[0,0,0,0,0,0,1]"))
        writeArchive(zip, files)
        assertFailsWith<ImportFailure> { backup.read(zip, scratch()) }
        val originalHash = dataFile.sha256()
        for (invalid in listOf(listOf(term.copy(text = "x".repeat(61))), listOf(term.copy(chains = "invalid")),
            listOf(term, term), (1..51).map { term.copy(id = Uuid.random(), text = "výraz " + it) })) {
            dataFile.writeText(snapshot.copy(watchTerms = invalid).encode())
            manifest.writeText(originalManifest.replace(originalHash, dataFile.sha256())
                .replace(counts, "[0,0,0,0,0,0," + invalid.size + "]"))
            writeArchive(zip, files)
            assertFailsWith<ImportFailure> { backup.read(zip, scratch()) }
            assertEquals(snapshot, repo.snapshot())
        }
    }

    private fun fixture(): DataSnapshot {
        val chain = cz.cartkit.shared.chain.ChainCatalog.entries.first()
        val known = repo.createStore(chain.name, chain.color)
        repo.editStore(known.id) { it.copy(chainId = chain.id) }
        val store = repo.createStore("U Lípy", 0xffff4fa5)
        val files = PhotoFiles(root)
        for (style in TileStyle.entries) {
            val card = repo.createCard(if (style == TileStyle.AUTO) known.id else store.id, "001", "CODE_128", "  ")
            fun photo(slot: PhotoSlot): String {
                val path = files.newPath(PhotoGroup.CARD, card.id, slot)
                val image = files.resolve(PhotoGroup.CARD, card.id, path)
                image.parentFile.mkdirs()
                TestImages.image(image, "jpg")
                image.copyTo(files.thumbnail(image))
                return path
            }
            val front = photo(PhotoSlot.FRONT)
            val back = photo(PhotoSlot.BACK)
            val custom = if (style == TileStyle.CUSTOM) photo(PhotoSlot.CUSTOM) else null
            repo.editCard(card.id) { it.copy(frontPhotoPath = front, backPhotoPath = back, customImagePath = custom,
                customerNumber = if (style == TileStyle.CUSTOM) "CUSTOMER-008" else null,
                favorite = true, tileStyle = style.name, note = "A,\"B\"\r\nC") }
        }
        val dead = repo.createCard(store.id, "099", "NONE", "099")
        repo.deleteCard(dead.id)
        val list = repo.createShoppingList("Pondělí", ListKind.STORE, storeId = store.id)
        repo.createListItem(list.id, "Chléb")
        root.resolve("logos").mkdir()
        TestImages.image(root.resolve(logoKey(chain.id)))
        return repo.snapshot()
    }
    private fun hashes(root: File) = root.walkTopDown().filter { it.isFile }.associate { it.relativeTo(root).path to it.sha256() }

    // M7 (11)
    @Test fun remindersRoundTripWithSixCountsAndOlderArchivesStillOpen() {
        val store = repo.createStore("U dubu", 42)
        val zip = dir.resolve("reminders.zip")
        val legacy = repo.snapshot()
        backup.export(legacy, root, scratch(), zip, "test")
        val legacyFiles = unpack(zip, scratch()) { true }
        assertFalse("reminders" in legacyFiles.getValue("data.json").readText())
        assertEquals(legacy, backup.read(zip, scratch()).snapshot)
        val removed = repo.createReminder(store.id, 127, 1439, false)
        repo.deleteReminder(removed.id)
        repo.createReminder(store.id, 33, 540)
        val expected = repo.snapshot()
        backup.export(expected, root, scratch(), zip, "test")
        assertEquals(expected, backup.read(zip, scratch()).snapshot)
        val files = unpack(zip, scratch()) { true }
        assertEquals(expected.encode(), files.getValue("data.json").readText())
        val manifest = files.getValue("manifest.json")
        val original = manifest.readText()
        val counts = "[1,0,0,0,0,2]"
        assertTrue(counts in original)
        for (invalid in listOf("[1,0,0,0,2]", "[1,0,0,0,0,1]")) {
            manifest.writeText(original.replace(counts, invalid))
            writeArchive(zip, files)
            assertEquals(ImportIssue.FORMAT, assertFailsWith<ImportFailure> { backup.read(zip, scratch()) }.issue)
        }
        assertEquals(expected, repo.snapshot())
        repo.selectBranch("globus", "9001", "Testov")
        val both = repo.snapshot()
        backup.export(both, root, scratch(), zip, "test")
        assertTrue("[1,0,0,0,1,2]" in unpack(zip, scratch()) { true }.getValue("manifest.json").readText())
        assertEquals(both, backup.read(zip, scratch()).snapshot)
    }

    @Test fun invalidReminderImportsAndCoordinatesDoNotChangeLocalRows() {
        val store = repo.createStore("U dubu", 42)
        val rule = repo.createReminder(store.id, 1, 0)
        val before = repo.snapshot()
        val invalid = listOf(
            before.copy(reminders = listOf(rule.copy(days = 0))),
            before.copy(reminders = listOf(rule.copy(days = 128))),
            before.copy(reminders = listOf(rule.copy(minuteOfDay = -1))),
            before.copy(reminders = listOf(rule.copy(minuteOfDay = 1440))),
            before.copy(reminders = listOf(rule, rule)),
            before.copy(reminders = listOf(rule.copy(storeId = Uuid.random()))),
            before.copy(stores = listOf(store.copy(deletedAt = 1))),
            before.copy(stores = listOf(store.copy(latitude = 91.0, longitude = 0.0))),
            before.copy(stores = listOf(store.copy(latitude = 0.0, longitude = -181.0))),
            before.copy(stores = listOf(store.copy(latitude = Double.NaN, longitude = 0.0))),
            before.copy(stores = listOf(store.copy(latitude = 0.0, longitude = Double.POSITIVE_INFINITY))),
        )
        for (bad in invalid) {
            assertFailsWith<ImportFailure> { repo.preview(bad, true) }
            assertEquals(before, repo.snapshot())
        }
        assertFailsWith<IllegalArgumentException> { repo.editStore(store.id) { it.copy(latitude = 91.0, longitude = 0.0) } }
        assertEquals(before, repo.snapshot())
        val count = ImportLimits.ENTITIES + 1
        val many = before.copy(reminders = List(count) { rule })
        assertEquals(ImportIssue.LIMIT, assertFailsWith<ImportFailure> { many.validate() }.issue)
        assertEquals(ExportIssue.ENTITY_COUNT, assertFailsWith<ExportFailure> {
            backup.export(many, root, scratch(), dir.resolve("too-many.zip"), "test")
        }.reason)
        val json = dir.resolve("limit.json")
        json.writeText("""{"reminders":[""" + List(count) { "{}" }.joinToString(",") + "]}")
        assertEquals(ImportIssue.LIMIT, assertFailsWith<ImportFailure> { json.jsonText() }.issue)
    }

    @Test fun reminderMergeOrderParentReinsertionAndReplacement() {
        val store = repo.createStore("U dubu", 42)
        val rule = repo.createReminder(store.id, 1, 0)
        val local = repo.snapshot()
        val different = rule.copy(days = 127)
        for ((remote, winner) in listOf(
            different to rule,
            different.copy(updatedAt = rule.updatedAt - 1, rev = 9) to rule,
            different.copy(rev = 2).let { it to it },
            different.copy(updatedAt = rule.updatedAt + 1).let { it to it },
        )) {
            val plan = repo.preview(local.copy(reminders = listOf(remote)), false)
            assertEquals(winner, plan.after.reminders.single())
        }
        val editedStore = store.copy(name = "U javoru", updatedAt = store.updatedAt + 2)
        repo.restore(repo.preview(local.copy(stores = listOf(editedStore)), false), "edit") { }
        assertEquals(local.copy(stores = listOf(editedStore)), repo.snapshot())

        val replacement = local.copy(reminders = listOf(different.copy(id = Uuid.random())))
        repo.restore(repo.preview(replacement, true), "replace", true) { }
        assertEquals(replacement, repo.snapshot())
    }

    @Test fun reminderProtectsStoreFromLastCardDeletionInEitherMergeDirection() {
        val store = repo.createStore("U dubu", 42)
        val card = repo.createCard(store.id, "1", "NONE", "1")
        val base = repo.snapshot()
        repo.deleteCard(card.id)
        val branchA = repo.snapshot()
        val tombstone = branchA.stores.single()
        assertNotNull(tombstone.deletedAt)

        repo.restore(repo.preview(base, true), "fork", true) { }
        val reminder = repo.createReminder(store.id, 1, 540, enabled = false)
        val branchB = repo.snapshot()
        for ((local, remote) in listOf(branchA to branchB, branchB to branchA)) {
            repo.restore(repo.preview(local, true), "branch", true) { }
            val plan = repo.preview(remote, false)
            assertEquals(listOf(RestoreConflict(store.id, ConflictKind.STORE_IN_USE)), plan.conflicts)
            repo.restore(plan, "merge") { }
            val result = repo.snapshot()
            assertEquals(store.copy(rev = tombstone.rev + 1, updatedAt = tombstone.updatedAt + 1), result.stores.single())
            assertEquals(reminder, result.reminders.single())
            assertEquals(branchA.cards.single(), result.cards.single())
            for (again in listOf(branchA, branchB)) {
                val repeated = repo.preview(again, false)
                assertTrue(repeated.conflicts.isEmpty())
                repo.restore(repeated, "repeat") { }
                assertEquals(result, repo.snapshot())
            }
        }

        // If the reminder's own tombstone wins, it no longer protects the store.
        repo.deleteReminder(reminder.id, reminder.rev)
        val deletedRule = repo.snapshot().reminders.single()
        val resolved = planRestore(branchA.copy(reminders = listOf(deletedRule)), branchB, false, store.updatedAt)
        assertTrue(resolved.conflicts.isEmpty())
        assertEquals(tombstone, resolved.after.stores.single())
    }

    @Test fun automaticStoreDeletionReservesLastRevisionForMerge() {
        val store = repo.createStore("U dubu", 42).copy(rev = MAX_REV - 1)
        val card = repo.createCard(store.id, "1", "NONE", "1")
        val base = repo.snapshot().copy(stores = listOf(store))
        repo.restore(repo.preview(base, true), "fork", true) { }
        repo.deleteCard(card.id)
        val deletion = repo.snapshot()
        assertEquals(store, deletion.stores.single())
        repo.restore(repo.preview(base, true), "fork", true) { }
        val reminder = repo.createReminder(store.id, 1, 540)
        val other = repo.snapshot()
        for ((left, right) in listOf(deletion to other, other to deletion)) {
            val result = planRestore(left, right, false, store.updatedAt)
            assertEquals(store, result.after.stores.single())
            assertEquals(reminder, result.after.reminders.single())
            assertNotNull(result.after.cards.single().deletedAt)
            assertTrue(result.conflicts.isEmpty())
            for (again in listOf(left, right)) {
                assertEquals(result.after, planRestore(result.after, again, false, store.updatedAt).after)
            }
        }
    }

    @Test fun legacyLastRevisionTombstonePreservesReferencedStore() {
        val store = repo.createStore("U dubu", 42)
        val rule = repo.createReminder(store.id, 1, 540)
        val referenced = repo.snapshot().copy(stores = listOf(store.copy(rev = MAX_REV - 1)))
        val ceiling = latestSyncTime(store.updatedAt)
        for (time in listOf(store.updatedAt + 1, ceiling)) {
            val tombstone = store.copy(name = "", deletedAt = time, updatedAt = time, rev = MAX_REV)
            val deleted = DataSnapshot(stores = listOf(tombstone))
            val expected = store.copy(updatedAt = minOf(time + 1, ceiling), rev = MAX_REV)
            val conflict = listOf(RestoreConflict(store.id, ConflictKind.STORE_IN_USE))
            for ((left, right) in listOf(referenced to deleted, deleted to referenced)) {
                val plan = planRestore(left, right, false, store.updatedAt)
                assertEquals(expected, plan.after.stores.single())
                assertEquals(rule, plan.after.reminders.single())
                assertEquals(conflict, plan.conflicts)
                for (again in listOf(left, right)) {
                    for ((a, b) in listOf(plan.after to again, again to plan.after)) {
                        val repeated = planRestore(a, b, false, store.updatedAt + 1)
                        assertEquals(plan.after, repeated.after)
                        assertEquals(if (again == deleted && time == ceiling) conflict else emptyList(), repeated.conflicts)
                    }
                }
            }
        }
    }

    @Test fun tiedStoreRenameAndTombstoneResolveIdenticallyWithLivingReminder() {
        val store = repo.createStore("U dubu", 42)
        val card = repo.createCard(store.id, "1", "NONE", "1")
        val base = repo.snapshot()
        repo.deleteCard(card.id)
        val deleted = repo.snapshot()
        repo.restore(repo.preview(base, true), "fork", true) { }
        val renamed = repo.editStore(store.id) { it.copy(name = "U javoru") }
        val rule = repo.createReminder(store.id, 1, 540)
        val referenced = repo.snapshot()
        val dead = deleted.stores.single()
        assertEquals(dead.updatedAt to dead.rev, renamed.updatedAt to renamed.rev)
        for ((left, right) in listOf(referenced to deleted, deleted to referenced)) {
            val plan = planRestore(left, right, false, store.updatedAt)
            assertEquals(renamed.copy(updatedAt = renamed.updatedAt + 1, rev = renamed.rev + 1), plan.after.stores.single())
            assertEquals(rule, plan.after.reminders.single())
            assertEquals(listOf(RestoreConflict(store.id, ConflictKind.STORE_IN_USE)), plan.conflicts)
            assertTrue(planRestore(plan.after, deleted, false, store.updatedAt).conflicts.isEmpty())
        }
    }

    @Test fun lastCardOfMaxRevisionStoreCanBeDeletedAndReaddedWithDifferentColor() {
        val store = repo.createStore("U dubu", 42).copy(rev = MAX_REV)
        val card = repo.createCard(store.id, "1", "NONE", "1")
        val imported = DataSnapshot(stores = listOf(store), cards = listOf(card))
        repo.restore(repo.preview(imported, true), "max-store", true) { }
        assertEquals(1L, card.rev)
        repo.deleteCard(card.id)
        assertEquals(store, repo.stores().single())
        assertTrue(repo.cards().isEmpty())
        assertEquals(2L, repo.cards(true).single().rev)
        val next = repo.saveCard(Uuid.random(), null, null, null, store.name, 17, "2", "NONE", "2", null) { it }
        assertEquals(store.id, next.storeId)
        assertEquals(next, repo.cards().single())
        val explicit = repo.saveCard(Uuid.random(), null, store.id, null, store.name, 18, "3", "NONE", "3", store) { it }
        assertEquals(store.id, explicit.storeId)
        assertEquals(store, repo.stores().single())
    }

    @Test fun addingToAnImportedEmptyMaxRevisionStoreKeepsItsColor() {
        val store = repo.createStore("U dubu", 42).copy(rev = MAX_REV)
        repo.restore(repo.preview(DataSnapshot(stores = listOf(store)), true), "max-empty", true) { }
        val added = repo.saveCard(Uuid.random(), null, null, null, store.name, 17, "1", "NONE", "1", null) { it }
        assertEquals(store.id, added.storeId)
        assertEquals(added, repo.cards().single())
        assertEquals(store, repo.stores().single())
    }

    @Test fun legacyBackupPreviewIncludesBranchSectionForMergeAndReplace() {
        val branch = repo.selectBranch("globus", "9001", "Testov")
        val legacy = decodeSnapshot("""{"stores":[],"cards":[],"lists":[],"items":[]}""")
        val merge = repo.preview(legacy, false)
        val replace = repo.preview(legacy, true)
        assertEquals(listOf(branch), merge.after.chainBranches)
        assertTrue(replace.after.chainBranches.isEmpty())
        // Branch choices follow watch terms in the dialog.
        assertEquals(Changes(0, 0, 0), merge.sections.getOrNull(6))
        assertEquals(Changes(0, 0, 1), replace.sections.getOrNull(6))
    }

    @Test fun changeSetCarriesActiveAndDeletedBranchChoices() {
        repo.selectBranch("globus", "9001", "Testov")
        repo.clearBranch("globus")
        val active = repo.selectBranch("globus", "9002", "Sever")
        val deleted = repo.snapshot().chainBranches.single { it.deletedAt != null }
        val empty = ChangeSet(emptyList(), emptyList(), emptyList(), emptyList())
        assertTrue(empty.chainBranches.isEmpty())
        val batch = empty.copy(chainBranches = listOf(deleted, active))
        assertEquals(listOf(deleted, active), batch.chainBranches)
    }

    @Test fun branchRoundTripConflictAndLegacySnapshot() {
        val first = repo.selectBranch("globus", "9001", "Testov")
        val edited = repo.selectBranch("globus", "9002", "Ukázkov")
        assertEquals(first.id, edited.id)
        assertEquals(first.rev + 1, edited.rev)
        assertEquals(first.updatedAt + 1, edited.updatedAt)
        repo.clearBranch("globus")
        assertNull(repo.branch("globus"))
        val dead = repo.snapshot().chainBranches.single()
        assertEquals(edited.rev + 1, dead.rev)
        assertEquals(dead.updatedAt, dead.deletedAt)
        val active = repo.selectBranch("globus", "9003", "Sever")
        val zip = dir.resolve("branches.zip")
        root.resolve("flyers/globus").mkdirs()
        root.resolve("flyers/globus/page.img").writeBytes(byteArrayOf(1))
        backup.export(repo.snapshot(), root, scratch(), zip, "test")
        ZipFile(zip).use { assertEquals(setOf("data.json", "manifest.json"), it.entries().asSequence().map { e -> e.name }.toSet()) }
        val imported = backup.read(zip, scratch()).snapshot
        repo.restore(repo.preview(DataSnapshot(), true), "clear", true) { }
        repo.restore(repo.preview(imported, true), "restore", true) { }
        assertEquals(imported, repo.snapshot())
        assertEquals(active, repo.branch("globus"))
        assertTrue(decodeSnapshot("""{"stores":[],"cards":[],"lists":[],"items":[]}""").chainBranches.isEmpty())
        val other = active.copy(id = Uuid.random())
        val invalid = DataSnapshot(chainBranches = listOf(active, other))
        assertFailsWith<ImportFailure> { repo.preview(invalid, true) }
        assertFails { driver.execute(null, "INSERT INTO chainBranch SELECT '${other.id}',createdAt,updatedAt,deletedAt,rev," +
            "chainId,branchId,branchName FROM chainBranch WHERE id='${active.id}'", 0) }
        val now = clock.now().toEpochMilliseconds()
        for (incoming in listOf(other, other.copy(rev = active.rev + 1), other.copy(updatedAt = active.updatedAt + 1))) {
            val merged = repo.preview(DataSnapshot(chainBranches = listOf(incoming)), false).after.chainBranches
            val order = compareBy<cz.cartkit.shared.model.ChainBranch>({ it.updatedAt }, { it.rev }, { it.id.toString() })
            val winner = maxOf(incoming, active, order)
            val loser = if (winner == incoming) active else incoming
            assertEquals(winner, merged.single { it.deletedAt == null })
            val time = maxOf(now, loser.updatedAt + 1)
            assertEquals(loser.copy(rev = loser.rev + 1, updatedAt = time, deletedAt = time), merged.single { it.id == loser.id })
        }
    }

    @Test fun branchTombstoneRemainsNewerWhenRemoteClockIsAhead() {
        val base = repo.selectBranch("globus", "9001", "Sever")
        val ahead = base.copy(updatedAt = base.updatedAt + 60_000)
        val winner = ahead.copy(id = Uuid.random(), updatedAt = ahead.updatedAt + 1)
        val local = DataSnapshot(chainBranches = listOf(ahead))
        val remote = DataSnapshot(chainBranches = listOf(winner))
        val now = clock.now().toEpochMilliseconds()
        val merged = planRestore(local, remote, false, now).after
        val removed = merged.chainBranches.single { it.id == ahead.id }
        assertEquals(ahead.updatedAt + 1, removed.updatedAt)
        assertEquals(removed.updatedAt, removed.deletedAt)
        assertEquals(ahead.rev + 1, removed.rev)
        assertEquals(removed, planRestore(merged, local, false, now).after.chainBranches.single { it.id == ahead.id })
    }

    @Test fun ownRoundTripAndRollback() {
        val expected = fixture()
        val originalFiles = hashes(root).filterKeys { !it.startsWith("logos/") }
        val zip = dir.resolve("backup.zip")
        backup.export(expected, root, scratch(), zip, "test")
        java.util.zip.ZipFile(zip).use { archive -> assertFalse(archive.entries().asSequence().any { it.name.startsWith("files/logos/") }) }
        root.resolve("logos").deleteRecursively() // Simulate startup migration before restore.
        val incoming = backup.read(zip, scratch())
        val empty = DataSnapshot()
        val files = RestoreFiles(root, repo)
        files.apply(repo.preview(empty, true), ImportedData(empty, emptyMap()), true)
        assertEquals(empty, repo.snapshot())
        val plan = repo.preview(incoming.snapshot, true)
        assertFailsWith<IllegalStateException> {
            files.apply(plan, incoming, true) { error("injected before commit") }
        }
        assertEquals(empty, repo.snapshot())
        assertTrue(hashes(root).isEmpty())
        files.apply(plan, incoming, true)
        assertEquals(expected, repo.snapshot())
        assertEquals(originalFiles, hashes(root))
        assertFailsWith<IllegalStateException> {
            files.apply(repo.preview(empty, true), ImportedData(empty, emptyMap()), true) { error("injected") }
        }
        assertEquals(expected, repo.snapshot())
        assertEquals(originalFiles, hashes(root))
        files.apply(repo.preview(expected, true), incoming, true)
        assertFalse(root.resolve("logos").walk().any { it.isFile })
    }

    @Test fun winnerOrderAndReferentialConflicts() {
        val base = repo.createStore("Lípa", 42)
        val card = repo.createCard(base.id, "A", "NONE", "A")
        val list = repo.createShoppingList("Dnes")
        val item = repo.createListItem(list.id, "Čaj")
        val local = repo.snapshot()
        val now = base.updatedAt + 100
        fun merge(incoming: DataSnapshot) = planRestore(local, incoming, false, now)
        val newer = card.copy(note = "A", updatedAt = card.updatedAt + 1)
        assertEquals(newer, merge(local.copy(cards = listOf(newer))).after.cards.single())
        val rev = card.copy(note = "B", rev = card.rev + 1)
        assertEquals(rev, merge(local.copy(cards = listOf(rev))).after.cards.single())
        assertEquals(card, merge(local.copy(cards = listOf(card.copy(note = "tie")))).after.cards.single())
        val added = card.copy(id = Uuid.random())
        assertEquals(2, merge(local.copy(cards = listOf(added))).after.cards.size)
        val dead = newer.copy(deletedAt = newer.updatedAt)
        assertEquals(dead.copy(createdAt = 0, number = "", barcodeValue = "", note = null),
            merge(local.copy(cards = listOf(dead))).after.cards.single())
        val remote = local.copy(stores = listOf(base.copy(deletedAt = now, updatedAt = now, rev = 2)),
            cards = emptyList(), lists = listOf(list.copy(deletedAt = now, updatedAt = now)), items = emptyList())
        val repaired = merge(remote)
        assertEquals(setOf(RestoreConflict(base.id, ConflictKind.STORE_IN_USE),
            RestoreConflict(item.id, ConflictKind.ITEM_OF_DELETED_LIST)), repaired.conflicts.toSet())
        assertEquals(base.copy(rev = 3, updatedAt = now + 1), repaired.after.stores.single())
        assertEquals(now, repaired.after.items.single().deletedAt)
        repo.editStore(base.id) { it.copy(name = "Nový") }
        assertEquals(ImportIssue.STALE, assertFailsWith<ImportFailure> { repo.restore(repaired, "test") { fail() } }.issue)
    }

    @Test fun catimaPngRoundTripPreservesValuesAndNotes() {
        val before = fixture()
        val zip = dir.resolve("catima.zip")
        catima.export(before, root, scratch(), zip, "test")
        ZipFile(zip).use { archive ->
            assertFalse(archive.getInputStream(archive.getEntry("catima.csv")).bufferedReader().use { "CUSTOMER-008" in it.readText() })
            assertTrue(archive.entries().asSequence().all { it.name == "catima.csv" || it.name.matches(Regex("""card_\d+_(front|back|icon)\.png""")) })
        }
        val restored = catima.read(zip, scratch(), DataSnapshot())
        fun rows(s: DataSnapshot) = s.cards.filter { it.deletedAt == null }.map { c ->
            listOf(s.stores.single { it.id == c.storeId }.name, c.number, c.barcodeFormat, c.barcodeValue, c.note, c.favorite)
        }
        assertEquals(rows(before), rows(restored.snapshot))
        assertTrue(restored.snapshot.cards.all { it.customerNumber == null })
        assertEquals(1, restored.snapshot.cards.count { it.tileStyle == "CUSTOM" })
        assertEquals(before.cards.count { it.deletedAt == null } * 4 + 2, restored.files.size)
    }

    @Test fun rescuedStoreOutranksFutureTombstoneOnRepeatedMerge() {
        val store = repo.createStore("Shop", 42)
        repo.createCard(store.id, "001", "NONE", "001")
        val deleted = store.copy(deletedAt = store.updatedAt + 500, updatedAt = store.updatedAt + 500, rev = 8)
        val remote = DataSnapshot(stores = listOf(deleted))
        val slowClock = store.updatedAt - 100
        val first = planRestore(repo.snapshot(), remote, false, slowClock)
        assertEquals(store.copy(updatedAt = deleted.updatedAt + 1, rev = 9), first.after.stores.single())
        val again = planRestore(first.after, remote, false, slowClock)
        assertTrue(again.conflicts.isEmpty())
        assertEquals(first.after, again.after)
    }

    @Test fun catimaCsvUsesMillisecondsForExpiryAndSecondsForLastUse() {
        val store = repo.createStore("Lípa", 42)
        val card = repo.createCard(store.id, "001", "NONE", "001")
        val saved = repo.editCard(card.id) { it.copy(validUntil = "2025-03-30", lastUsedAt = 1730493938000L) }
        val file = dir.resolve("dates.zip")
        catima.export(repo.snapshot(), root, scratch(), file, "test")
        ZipFile(file).use { zip ->
            val csv = zip.getInputStream(zip.getEntry("catima.csv")).bufferedReader().use { it.readText() }
            val table = csvSections(csv)[2]
            val fields = table[0].zip(table[1]).toMap()
            assertEquals("1743289200000", fields["expiry"]) // Prague midnight before the DST change
            assertEquals("1730493938", fields["lastused"])
        }
        val restored = catima.read(file, scratch(), DataSnapshot()).snapshot.cards.single()
        assertEquals(saved.validUntil, restored.validUntil)
        assertEquals(saved.lastUsedAt, restored.lastUsedAt)
    }

    @Test fun catimaExportStopsConvertingAndCleansScratchAtLimit() {
        val store = repo.createStore("Shop", 42)
        val files = PhotoFiles(root)
        repeat(13) {
            val c = repo.createCard(store.id, "001", "NONE", "001")
            val path = files.newPath(PhotoGroup.CARD, c.id, PhotoSlot.FRONT)
            val image = root.resolve(path)
            image.parentFile.mkdirs()
            TestImages.image(image, "jpg")
            repo.editCard(c.id) { row -> row.copy(frontPhotoPath = path) }
        }
        var converted = 0
        val encoder = object : TransferImages by TestImages {
            override fun png(source: File, output: File) {
                converted++
                java.io.RandomAccessFile(output, "rw").use { it.setLength(9L * ImportLimits.MIB) }
            }
        }
        val work = scratch()
        val target = dir.resolve("too-large.zip")
        val failure = assertFailsWith<ImportFailure> {
            CatimaFormat(encoder, clock, ZoneId.of("Europe/Prague")).export(repo.snapshot(), root, work, target, "test")
        }
        assertEquals(ImportIssue.LIMIT, failure.issue)
        assertTrue(converted in 1 until 13)
        assertTrue(work.listFiles()!!.isEmpty())
        assertFalse(target.exists())
    }

    @Test fun useOnlyMergeKeepsCompleteLocalCardPhotoBytes() {
        val data = fixture()
        val card = data.cards.first { it.frontPhotoPath != null }
        val path = requireNotNull(card.frontPhotoPath)
        val main = root.resolve(path)
        val thumb = PhotoFiles(root).thumbnail(main)
        val used = card.copy(lastUsedAt = clock.now().toEpochMilliseconds())
        val remote = data.copy(cards = data.cards.map { if (it.id == card.id) used else it })
        val zip = dir.resolve("photos.zip")
        backup.export(remote, root, scratch(), zip, "test")
        val incoming = backup.read(zip, scratch())
        for ((file, size) in listOf(main to 7, thumb to 3)) {
            check(ImageIO.write(BufferedImage(size, size, BufferedImage.TYPE_INT_RGB), "jpg", file))
        }
        val expected = listOf(main.readBytes(), thumb.readBytes())
        val files = RestoreFiles(root, repo)
        files.apply(repo.preview(incoming.snapshot, false), incoming, false)
        assertContentEquals(expected[0], main.readBytes())
        assertContentEquals(expected[1], thumb.readBytes())
    }

    @Test fun mergeRepairsIncompleteCardPairFromVerifiedZip() {
        val data = fixture()
        val path = requireNotNull(data.cards.first { it.frontPhotoPath != null }.frontPhotoPath)
        val main = root.resolve(path)
        val thumb = PhotoFiles(root).thumbnail(main)
        val zip = dir.resolve("photos.zip")
        backup.export(data, root, scratch(), zip, "test")
        val incoming = backup.read(zip, scratch())
        Files.delete(main.toPath())
        thumb.writeText("remaining local thumbnail")
        RestoreFiles(root, repo).apply(repo.preview(incoming.snapshot, false), incoming, false)
        assertContentEquals(incoming.files.getValue(path).readBytes(), main.readBytes())
        assertContentEquals(incoming.files.getValue(thumb.relativeTo(root).invariantSeparatorsPath).readBytes(), thumb.readBytes())
    }

    @Test fun mergePersistsVersionsAndPreservesDependentMedia() {
        val before = fixture()
        val originalFiles = hashes(root)
        val incoming = before.copy(stores = before.stores.map { it.copy(name = it.name + " II", rev = it.rev + 1) },
            cards = emptyList(), lists = emptyList(), items = emptyList())
        val plan = repo.preview(incoming, false)
        RestoreFiles(root, repo).apply(plan, ImportedData(incoming, emptyMap()), false)
        assertEquals(before.copy(stores = incoming.stores), repo.snapshot())
        assertEquals(originalFiles, hashes(root))
    }

    @Test fun openDraftCannotOverwriteMergedCardAtSameRevision() {
        val store = repo.createStore("Lípa", 42)
        val draft = repo.createCard(store.id, "001", "NONE", "001")
        val path = PhotoFiles(root).newPath(PhotoGroup.CARD, draft.id, PhotoSlot.FRONT)
        val source = dir.resolve("new.jpg").also { TestImages.image(it, "jpg") }
        val winner = draft.copy(updatedAt = draft.updatedAt + 1, frontPhotoPath = path)
        val incoming = repo.snapshot().copy(cards = listOf(winner))
        val files = mapOf(path to source, path.removeSuffix(".jpg") + "-thumb.jpg" to source)
        RestoreFiles(root, repo).apply(repo.preview(incoming, false), ImportedData(incoming, files), false)
        val before = hashes(root)
        assertFailsWith<StaleCardDraft> {
            repo.saveCard(draft.id, draft, store.id, null, store.name, store.colorArgb, draft.number,
                draft.barcodeFormat, draft.barcodeValue, store) { draft.copy(note = "stale") }
        }
        assertEquals(winner, repo.cards().single())
        assertEquals(before, hashes(root))
        assertEquals(source.sha256(), root.resolve(path).sha256())
    }

    @Test fun interruptedDirectorySwitchRecoversBeforeReading() {
        val before = fixture()
        val expected = hashes(root)
        val journal = root.resolve(".restore")
        for (group in listOf("cards", "items", "logos")) journal.resolve("next/$group").mkdirs()
        journal.resolve("old").mkdir()
        journal.resolve("ready").writeText(Uuid.random().toString())
        Files.move(root.resolve("cards").toPath(), journal.resolve("old/cards").toPath())
        Files.move(journal.resolve("next/cards").toPath(), root.resolve("cards").toPath())
        RestoreFiles(root, repo).recover()
        assertEquals(before, repo.snapshot())
        assertEquals(expected, hashes(root))
    }

    @Test fun catimaHeadersDatesAndUnknownFormats() {
        val existing = repo.createStore("U Lípy", 18)
        val csv = dir.resolve("input.csv")
        val lines = listOf("_id,note,store,cardid,unknown,barcodetype,barcodeid,lastused,expiry,starstatus,headercolor,validfrom",
            "1,\"a,\"\"b\"\"\nc\",U Lipy,001,x,MAXICODE,,1730493938,1453633200000,1,-45147,1730493938",
            "2,,Testmarket,002,x,,,1730493938000,,0,-45147,",
            "3,,U Lipy,003,x,NEW_FORMAT,,,,,")
        csv.writeText("\uFEFF2\n\n_id\nGroup\n\n" + lines.joinToString("\n") + "\n\ncardId,groupId\n1,Group\n")
        val result = catima.read(csv, scratch(), repo.snapshot())
        val first = result.snapshot.cards.first()
        assertEquals(2, result.snapshot.cards.size)
        assertEquals(existing.id, first.storeId)
        assertEquals("a,\"b\"\nc", first.note)
        assertEquals(1730493938000, first.lastUsedAt)
        assertEquals(first.lastUsedAt, result.snapshot.cards.last().lastUsedAt)
        assertEquals("2016-01-24", first.validUntil)
        assertTrue(first.favorite)
        assertEquals("001", first.barcodeValue)
        assertEquals("NONE", result.snapshot.cards.last().barcodeFormat)
        assertEquals(0xffff4fa5L, result.snapshot.stores.last().colorArgb)
        assertEquals(setOf("MAXICODE"), result.unreadable)
        assertEquals(listOf("3 (NEW_FORMAT)"), result.skipped)
        assertEquals(99_999_999_999_000L, catimaMillis("99999999999"))
        assertEquals(100_000_000_000L, catimaMillis("100000000000"))
        csv.writeText(csv.readText().replaceFirst("2\n", "3\n"))
        assertEquals(ImportIssue.VERSION, assertFailsWith<ImportFailure> { catima.read(csv, scratch(), repo.snapshot()) }.issue)
    }

    @Test fun catimaMatchesThePickerForLegacyDuplicatesInAnySnapshotOrder() {
        val left = repo.createStore("U Lípy", 42)
        val right = repo.createStore("U Lípy", 43)
        val csv = dir.resolve("duplicates.csv")
        csv.writeText("2\n\n_id\n\n_id,store,cardid,barcodetype\n1,U Lipy,1,NONE\n\ncardId,groupId\n")
        // Exercise the UUID tie-break first and then an active card on the other UUID.
        val tieWinner = minOf(left.id, right.id)
        for (expected in listOf(tieWinner, maxOf(left.id, right.id))) {
            if (expected != tieWinner) repo.createCard(expected, "2", "NONE", "2")
            val local = repo.snapshot()
            assertEquals(expected, repo.selectableStores().single().id)
            for (rows in listOf(local.stores, local.stores.reversed())) {
                val imported = catima.read(csv, scratch(), local.copy(stores = rows))
                assertEquals(expected, imported.snapshot.cards.single().storeId)
            }
        }

        // An older name of the same chain also resolves to its preferred ID.
        val current = repo.cards().single().storeId
        repo.editStore(current) { it.copy(chainId = "lidl", name = "Lidl") }
        repo.editStore(tieWinner) { it.copy(chainId = "lidl") }
        assertEquals(current, repo.selectableStores().single().id)
        assertEquals(current, catima.read(csv, scratch(), repo.snapshot()).snapshot.cards.single().storeId)
    }

    @Test fun catimaMatchesAliasesAndKeepsUnknownStoresCustom() {
        val csv = dir.resolve("aliases.csv")
        csv.writeText("2\n\n_id\n\n_id,store,cardid,barcodetype\n" +
            "1,H&M,1,NONE\n2,Hm,2,NONE\n3,Hm Zahrada,3,NONE\n\ncardId,groupId\n")
        val previous = repo.createStore("h & m", 42)
        val removed = repo.createStore("H&M", 43)
        repo.deleteStore(removed.id)
        val data = catima.read(csv, scratch(), repo.snapshot()).snapshot
        assertEquals(previous.id, data.cards.first().storeId)
        assertEquals(listOf("hm", null), data.stores.map { it.chainId })
        assertEquals(data.cards[0].storeId, data.cards[1].storeId)
        assertNotEquals(data.cards[0].storeId, data.cards[2].storeId)
        val merge = repo.preview(data, false)
        val identified = previous.copy(chainId = "hm", rev = previous.rev + 1)
        assertEquals(identified, merge.after.stores.single { it.chainId == "hm" })
        assertEquals(2, merge.after.stores.count { it.deletedAt == null })
        repo.restore(merge, "catima") {}
        assertEquals(identified, catima.read(csv, scratch(), repo.snapshot()).snapshot.stores.first())
    }

    @Test fun catimaReusesUniqueCustomStoreEvenWhenAnotherAliasComesFirst() {
        val csv = dir.resolve("aliases.csv")
        csv.writeText("2\n\n_id\n\n_id,store,cardid,barcodetype\n1,Clubcard,1,NONE\n2,Tesco,2,NONE\n\ncardId,groupId\n")
        val previous = repo.createStore("Tésco", 42)
        fun read() = catima.read(csv, scratch(), repo.snapshot()).snapshot
        val unique = read()
        assertEquals(previous.copy(chainId = "tesco", rev = previous.rev + 1), unique.stores.single())
        assertEquals(listOf(previous.id, previous.id), unique.cards.map { it.storeId })

        val second = repo.createStore("TESCO", 43)
        val ambiguous = read()
        val newStore = ambiguous.stores.single()
        assertEquals("tesco", newStore.chainId)
        assertTrue(newStore.id !in setOf(previous.id, second.id))
        assertEquals(listOf(newStore.id, newStore.id), ambiguous.cards.map { it.storeId })

        repo.editStore(second.id) { it.copy(chainId = "tesco") }
        assertEquals(second.id, read().stores.single().id)
    }

    @Test fun catimaVersionsAReusedStoreAtTheRevisionLimit() {
        val previous = repo.createStore("Lutz", 42).copy(rev = MAX_REV)
        val csv = dir.resolve("lutz.csv")
        csv.writeText("2\n\n_id\n\n_id,store,cardid,barcodetype\n1,Lutz,1,NONE\n\ncardId,groupId\n")
        fun read(store: cz.cartkit.shared.model.Store) =
            catima.read(csv, scratch(), DataSnapshot(stores = listOf(store))).snapshot
        assertEquals(previous.copy(chainId = "xxxlutz", updatedAt = previous.updatedAt + 1), read(previous).stores.single())
        val exhausted = previous.copy(updatedAt = latestSyncTime(clock.now().toEpochMilliseconds()))
        assertEquals(ImportIssue.SYNC_RANGE, assertFailsWith<ImportFailure> { read(exhausted) }.issue)
    }

    @Test fun nativeRestoreRecognizesNormalizedChainNameAndPreservesUuid() {
        val original = repo.createStore("Tésco", 42)
        val zip = dir.resolve("name.zip")
        backup.export(repo.snapshot(), root, scratch(), zip, "test")
        val raw = backup.read(zip, scratch()).snapshot
        val expected = original.copy(chainId = "tesco", rev = original.rev + 1)
        val merge = repo.preview(raw, false)
        assertEquals(expected, merge.after.stores.single())
        assertEquals(expected, repo.preview(raw, true).after.stores.single())
        repo.restore(merge, "identify") {}
        assertEquals(expected, repo.preview(raw, false).after.stores.single())
        repo.editStore(original.id) { it.copy(name = "Přejmenováno", chainId = null) }
        assertNull(repo.preview(raw, false).after.stores.single().chainId)
    }

    @Test fun nativeRestoreKeepsAliasOnlyAndLocalOnlyStoresCustom() {
        val local = repo.createStore("Tesco", 42)
        val aliases = listOf("Tip", "Lutz", "Clubcard").map { repo.createStore(it, 43) }
        val incoming = DataSnapshot(stores = aliases)
        assertEquals(aliases, repo.preview(incoming, true).after.stores)
        assertEquals((aliases + local).toSet(), repo.preview(incoming, false).after.stores.toSet())
    }

    @Test fun catimaNormalizesGtinAndPreviewsInvalidCodes() {
        val csv = dir.resolve("codes.csv")
        csv.writeText("2\n\n_id\n\n_id,store,cardid,barcodetype\n" +
            "1,Shop,590123412345,EAN_13\n2,Shop,0425261,UPC_E\n" +
            "3,Shop,abc,CODE_39\n4,Shop,5901234123458,EAN_13\n\ncardId,groupId\n")
        val imported = catima.read(csv, scratch(), DataSnapshot())
        val cards = imported.snapshot.cards
        assertEquals(BarcodeError.LENGTH, barcodeEditError(null, BarcodeFormat.EAN_13, "590124123457", null))
        assertEquals(BarcodeError.LENGTH, barcodeEditError(cards.first(), BarcodeFormat.EAN_13, "590124123457", null))
        assertEquals(BarcodeError.LENGTH, barcodeEditError(null, BarcodeFormat.EAN_13, cards.first().number, null))
        assertEquals(listOf("5901234123457", "04252614", "abc", "5901234123458"), cards.map { it.barcodeValue })
        assertEquals("0425261", cards[1].number)
        assertEquals(listOf("4 (EAN_13)"), imported.invalidCodes)
        for (c in cards.take(3)) assertTrue(generateBarcode(BarcodeFormat.valueOf(c.barcodeFormat), c.barcodeValue) is BarcodeImage.Ready)
        val invalid = cards.last()
        assertNull(barcodeEditError(invalid, BarcodeFormat.EAN_13, invalid.barcodeValue, null))
        assertEquals(BarcodeError.CHECKSUM, barcodeEditError(invalid, BarcodeFormat.EAN_13, "5901234123459", null))
        RestoreFiles(root, repo).apply(repo.preview(imported.snapshot, false), imported, false)
        val store = repo.stores().single()
        repo.saveCard(invalid.id, invalid, store.id, store.chainId, store.name, store.colorArgb,
            invalid.number, invalid.barcodeFormat, invalid.barcodeValue, store) { it.copy(note = "Updated") }
        val saved = repo.cards().single { it.id == invalid.id }
        assertEquals("Updated", saved.note)
        assertEquals(invalid.barcodeValue, saved.barcodeValue)
    }
}
