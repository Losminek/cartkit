package cz.cartkit.shared.backup

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import cz.cartkit.shared.ShoppingRepository
import cz.cartkit.shared.ItemSource
import cz.cartkit.shared.ListKind
import cz.cartkit.shared.db.NakupyDatabase
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.*
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.serialization.json.*
import org.testng.annotations.AfterMethod
import org.testng.annotations.BeforeMethod
import org.testng.annotations.DataProvider
import org.testng.annotations.Test

class ArchiveValidationTest {
    private lateinit var dir: File
    private lateinit var live: File
    private lateinit var stage: File
    private lateinit var driver: JdbcSqliteDriver
    private lateinit var repo: ShoppingRepository
    private lateinit var snapshot: DataSnapshot
    private val format = NativeZipFormat(TestImages, Clock.System)
    private val catima = CatimaFormat(TestImages, Clock.System, java.time.ZoneId.of("Europe/Prague"))
    @BeforeMethod fun open() {
        dir = Files.createTempDirectory("archive-test-").toFile()
        live = dir.resolve("live").apply { mkdir() }
        stage = dir.resolve("scratch").apply { mkdir() }
        live.resolve("existing").writeText("unchanged")
        driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        NakupyDatabase.Schema.create(driver)
        repo = ShoppingRepository(driver, Clock.System)
        val store = repo.createStore("Lípa", 42)
        repo.createCard(store.id, "001", "NONE", "001")
        snapshot = repo.snapshot()
    }
    @AfterMethod fun close() { driver.close(); dir.deleteRecursively() }

    private fun rejected(issue: ImportIssue? = null, block: () -> Unit) {
        val hash = live.resolve("existing").sha256()
        val failure = assertFailsWith<ImportFailure> { block() }
        if (issue != null) assertEquals(issue, failure.issue)
        assertEquals(snapshot, repo.snapshot())
        assertEquals(listOf("existing"), live.list()?.toList())
        assertEquals(hash, live.resolve("existing").sha256())
        assertFalse(dir.resolve("x").exists())
    }
    private fun raw(vararg entries: Pair<String, ByteArray>): File {
        val archive = File.createTempFile("input-", ".zip", stage)
        ZipOutputStream(archive.outputStream()).use { zip ->
            entries.forEach { (name, bytes) -> zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry() }
        }
        return archive
    }
    private fun own(data: String = snapshot.encode(), extra: Map<String, File> = emptyMap(),
        change: (JsonObject) -> JsonObject = { it }): File {
        val seed = stage.resolve("seed.zip")
        format.export(snapshot, live, stage, seed, "test", true)
        val entries = unpack(seed, stage) { true }.toMutableMap()
        entries.getValue("data.json").writeText(data)
        entries.putAll(extra)
        val manifest = entries.getValue("manifest.json")
        val original = Json.parseToJsonElement(manifest.readText()).jsonObject
        val hashes = JsonObject((entries - "manifest.json").mapValues { JsonPrimitive(it.value.sha256()) })
        manifest.writeText(change(JsonObject(original + ("sha256" to hashes))).toString())
        return stage.resolve("input.zip").also { writeArchive(it, entries) }
    }
    @Test fun legacyV1EmptyFieldsSurviveRestoreAndExport() {
        val list = repo.createShoppingList("Pátek")
        repo.createListItem(list.id, "Čaj")
        snapshot = repo.snapshot()
        val legacy = snapshot.copy(
            stores = snapshot.stores.map { it.copy(name = "") },
            cards = snapshot.cards.map { it.copy(number = "", barcodeValue = "") },
            lists = listOf(list.copy(name = "")),
        )
        val incoming = format.read(own(legacy.encode()), stage).snapshot
        repo.restore(repo.preview(incoming, true), "legacy", true) { }
        val output = dir.resolve("export.zip")
        format.export(repo.snapshot(), live, stage, output, "test", false)
        assertEquals(legacy, format.read(output, stage).snapshot)
    }

    @Test fun branchLimitsAndDuplicateSelectionRejectZipBeforeWrite() {
        val branch = repo.selectBranch("globus", "9001", "Testov")
        snapshot = repo.snapshot()
        val invalid = snapshot.copy(chainBranches = listOf(branch, branch.copy(id = Uuid.random())))
        rejected(ImportIssue.FORMAT) { format.read(own(invalid.encode()), stage) }
        val oversized = """{"chainBranches":[${List(5001) { "{}" }.joinToString(",")}]}"""
        rejected(ImportIssue.LIMIT) { format.read(own(oversized), stage) }
        val legacy = snapshot.copy(chainBranches = emptyList())
        val oldZip = own(legacy.encode()) { JsonObject(it + ("counts" to JsonArray(listOf(1,1,0,0).map(::JsonPrimitive)))) }
        assertEquals(legacy, format.read(oldZip, stage).snapshot)
    }

    @DataProvider(name = "listDefect")
    fun listDefects() = listOf("badDate", "shortDate", "blank", "partial", "range", "width", "height",
        "page", "negativePage", "cropSource", "itemSource", "lists", "items").map { arrayOf(it) }.toTypedArray()

    @Test(dataProvider = "listDefect") fun rejectsMalformedShoppingDataInNativeZip(defect: String) {
        val day = repo.createShoppingList("Den", ListKind.DAY, date = "2026-12-05")
        val item = repo.createListItem(day.id, "Sýr")
        snapshot = repo.snapshot()
        val crop = item.copy(source = ItemSource.FLYER_CROP, flyerId = "leták", flyerPage = 0L,
            cropLeft = 0.0, cropRight = 1.0, cropTop = 0.0, cropBottom = 1.0)
        val data = when (defect) {
            "lists", "items" -> {
                val count = if (defect == "lists") 5001 else 20001
                "{\"" + defect + "\":[" + List(count) { "{}" }.joinToString(",") + "]}"
            }
            "badDate", "shortDate" -> snapshot.copy(lists = listOf(day.copy(
                date = if (defect == "badDate") "2026-13-40" else "2026-2-5"))).encode()
            else -> {
                val invalid = when (defect) {
                    "blank" -> item.copy(text = " ")
                    "partial" -> crop.copy(cropTop = null)
                    "range" -> crop.copy(cropRight = 1.1)
                    "width" -> crop.copy(cropLeft = 1.0)
                    "height" -> crop.copy(cropBottom = 0.0)
                    "page" -> item.copy(flyerPage = 0)
                    "negativePage" -> crop.copy(flyerPage = -1)
                    "cropSource" -> item.copy(source = ItemSource.FLYER_CROP)
                    "itemSource" -> item.copy(source = ItemSource.FLYER_ITEM)
                    else -> error("Unknown fixture")
                }
                snapshot.copy(items = listOf(invalid)).encode()
            }
        }
        val input = own(data)
        rejected(if (defect in setOf("lists", "items")) ImportIssue.LIMIT else ImportIssue.FORMAT) {
            format.read(input, stage)
        }
    }

    @Test fun invalidEntryNamesInBothFormats() {
        for (name in listOf("../x", "/abs", "files/../../x", "files\\x", "x\u0000y", "x".repeat(201), "extra.dat")) {
            val file = raw(name to byteArrayOf(1))
            rejected(ImportIssue.PATH) { format.read(file, stage) }
            rejected(ImportIssue.PATH) { catima.read(file, stage, snapshot) }
        }
    }

    @Test fun bothImportsRejectOversizedNoteBeforeChangingData() {
        val note = "x".repeat(3 * 1024 * 1024)
        val oversized = snapshot.cards.single().copy(note = note)
        val archive = own(snapshot.copy(cards = listOf(oversized)).encode())
        rejected(ImportIssue.LIMIT) { format.read(archive, stage) }
        val csv = stage.resolve("input.csv")
        csv.writeText("2\n\n_id\n\n_id,store,cardid,note\n1,Shop,001,$note\n\ncardId,groupId\n")
        rejected(ImportIssue.LIMIT) { catima.read(csv, stage, snapshot) }
    }

    @Test fun localWritesEnforceFieldBudgets() {
        val card = snapshot.cards.single()
        val exact = "ě".repeat(2048)
        val edited = repo.editCard(card.id) { it.copy(note = exact) }
        assertFailsWith<IllegalArgumentException> { repo.editCard(card.id) { it.copy(note = exact + "x") } }
        assertEquals(edited, repo.cards().single())
        assertFailsWith<IllegalArgumentException> { repo.createStore("x".repeat(257), 42) }
        assertFailsWith<IllegalArgumentException> { repo.createCard(card.storeId, "x".repeat(4097), "NONE", "") }
        val list = repo.createShoppingList("List")
        assertFailsWith<IllegalArgumentException> { repo.createListItem(list.id, "x".repeat(1025)) }
    }
    @Test fun duplicateAndEncryptedEntries() {
        val first = "catima.csv"
        val file = raw(first to byteArrayOf(1), "catimo.csv" to byteArrayOf(2))
        val bytes = file.readBytes()
        val other = "catimo.csv".encodeToByteArray()
        for (i in 0..bytes.size - other.size) if (other.indices.all { j -> bytes[i+j] == other[j] }) {
            first.encodeToByteArray().copyInto(bytes, i)
        }
        file.writeBytes(bytes)
        rejected(ImportIssue.PATH) { catima.read(file, stage, snapshot) }
        for (name in listOf("catima.csv", "data.json")) {
            val encrypted = raw(name to byteArrayOf(1))
            val data = encrypted.readBytes()
            data[6] = (data[6].toInt() or 1).toByte()
            encrypted.writeBytes(data)
            rejected(ImportIssue.ENCRYPTED) {
                if (name == "catima.csv") catima.read(encrypted, stage, snapshot) else format.read(encrypted, stage)
            }
        }
    }
    @Test fun compressedAndStreamingBudgets() {
        val repetitive = raw("catima.csv" to ByteArray(8192))
        rejected(ImportIssue.LIMIT) { catima.read(repetitive, stage, snapshot) }
        val payload = ByteArray(200) { it.toByte() }
        val file = raw("data.json" to payload, "file" to payload)
        for (limits in listOf(ArchiveLimits(input = 32), ArchiveLimits(entries = 1), ArchiveLimits(text = 100),
            ArchiveLimits(entry = 150), ArchiveLimits(total = 399))) {
            rejected(ImportIssue.LIMIT) { unpack(file, stage, limits) { true } }
        }
    }
    @Test fun versionsHashesReferencesAndDepth() {
        rejected(ImportIssue.FORMAT) { format.read(raw("data.json" to byteArrayOf(1)), stage) }
        rejected(ImportIssue.VERSION) { format.read(own { JsonObject(it + ("version" to JsonPrimitive(2))) }, stage) }
        rejected(ImportIssue.HASH) { format.read(own { JsonObject(it + ("sha256" to JsonObject(emptyMap()))) }, stage) }
        rejected(ImportIssue.LIMIT) { format.read(own("[".repeat(33) + "]".repeat(33)), stage) }
        val bad = snapshot.cards.single().copy(storeId = Uuid.random())
        rejected(ImportIssue.RELATION) { format.read(own(snapshot.copy(cards = listOf(bad)).encode()), stage) }
        rejected { format.read(own(snapshot.encode().replace(bad.id.toString(), "broken")), stage) }
        val many = List(5001) { snapshot.cards.single().copy(id = Uuid.random()) }
        rejected(ImportIssue.LIMIT) { format.read(own(snapshot.copy(cards = many).encode()), stage) }
    }
    @Test fun rejectPathsInRowsIncludingTombstones() {
        val card = snapshot.cards.single()
        for (path in listOf("../../databases/nakupy.db", "/abs", "cards/" + Uuid.random() + "/front-" + Uuid.random() + ".jpg")) {
            for (row in listOf(card.copy(frontPhotoPath = path), card.copy(backPhotoPath = path),
                card.copy(customImagePath = path, deletedAt = card.updatedAt))) {
                rejected(ImportIssue.PATH) { format.read(own(snapshot.copy(cards = listOf(row)).encode()), stage) }
            }
        }
    }
    @Test fun rejectInvalidRasterAndUnexpectedFiles() {
        val key = "files/" + logoKey(knownChains.first())
        val image = stage.resolve("test.png")
        image.writeText("<html/>")
        rejected(ImportIssue.IMAGE) { format.read(own(extra = mapOf(key to image)), stage) }
        javax.imageio.ImageIO.write(java.awt.image.BufferedImage(513, 10, java.awt.image.BufferedImage.TYPE_INT_RGB), "png", image)
        rejected(ImportIssue.IMAGE) { format.read(own(extra = mapOf(key to image)), stage) }
        TestImages.image(image)
        val unknown = "files/cards/" + Uuid.random() + "/front-" + Uuid.random() + ".jpg"
        rejected(ImportIssue.PATH) { format.read(own(extra = mapOf(unknown to image)), stage) }
    }
}
