package cz.cartkit.shared

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import cz.cartkit.shared.db.NakupyDatabase
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Clock
import org.testng.annotations.Test

class MigrationTest {
    @Test fun dayListAndPhotoSurviveFromOneToCurrentSchema() = assertPhotoMigration(1)

    @Test fun dayListAndPhotoSurviveFromSixToCurrentSchema() = assertPhotoMigration(6)

    @Test fun watchMigrationPreservesVersionSeven() = assertPhotoMigration(7)

    @Test fun customerNumberMigrationPreservesVersionEightCards() = assertPhotoMigration(8)

    @Test fun branchMigrationPreservesVersionNine() = assertPhotoMigration(9)

    // 1.1 contains migrations through 11.sqm (schema 12). 12.sqm upgrades it to schema 13.
    @Test fun dataFoundationPreservesVersionTwelve() = assertPhotoMigration(12)

    @Test fun localUsageSeedsOnlyActivePreviouslyUsedCardsStartingAtVersionNine() =
        assertPhotoMigration(9, checkUsage = true)

    private fun assertPhotoMigration(startVersion: Long, checkUsage: Boolean = false) {
        val relative = "src/commonMain/sqldelight/1.db"
        val original = listOf(java.io.File(relative), java.io.File("shared", relative)).first { it.isFile }
        val copy = java.nio.file.Files.createTempFile("list-migration-", ".db").toFile()
        try {
            original.copyTo(copy, overwrite = true)
            val properties = java.util.Properties().apply { setProperty("foreign_keys", "true") }
            JdbcSqliteDriver("jdbc:sqlite:" + copy.absolutePath, properties).use { driver ->
                val ids = (1..5).map { kotlin.uuid.Uuid.random() }
                val (store, card, list, item, deleted) = ids
                val path = "items/$item/item-" + kotlin.uuid.Uuid.random() + ".jpg"
                val thumb = path.removeSuffix(".jpg") + "-thumb.jpg"
                val hash = "ab".repeat(32)
                fun sql(stmt: String) { driver.execute(null, stmt, 0) }
                sql("INSERT INTO store VALUES ('$store',1,5,NULL,3,'U Lípy',NULL,42,1,1,NULL,NULL)")
                sql("INSERT INTO card VALUES ('$card',2,6,NULL,4,'$store','001','NONE','001',NULL,NULL,NULL,NULL,NULL)")
                sql("INSERT INTO shoppingList VALUES ('$list',3,7,NULL,5,'Sobota','DAY',NULL,'2026-12-05',0)")
                sql("INSERT INTO listItem VALUES ('$item',4,8,NULL,6,'$list','Sýr','2','ks','Jídlo','Tvrdý',1,2," +
                    "'FLYER_CROP','letak',3,0.1,0.2,0.8,0.9,'$path','$thumb','$hash','FLYER')")
                sql("INSERT INTO listItem (id,createdAt,updatedAt,deletedAt,rev,listId,text,checked,position,source) " +
                    "VALUES ('$deleted',5,9,9,7,'$list','Čaj',0,3,'MANUAL')")

                // Compare every v1 column in stable row order, including NULLs.
                fun rows(table: String, columns: Int) = driver.executeQuery(null, "SELECT * FROM $table ORDER BY 1", { cursor ->
                    val result = mutableListOf<List<String?>>()
                    while (cursor.next().value) result += List(columns) { cursor.getString(it) }
                    app.cash.sqldelight.db.QueryResult.Value(result)
                }, 0).value
                var tables = mapOf("store" to 12, "card" to 14, "shoppingList" to 10, "listItem" to 24)
                if (startVersion > 1) NakupyDatabase.Schema.migrate(driver, 1, startVersion)
                if (startVersion == 7L) {
                    val extra = mapOf(
                        "reminder" to "'$store',1,5,NULL,2,'$store',33,600,1",
                        "logoCache" to "'lidl',NULL,1,0,0",
                        "restoreGeneration" to "'generation'",
                        "chainBranch" to "'$store',1,5,NULL,2,'kaufland','3300','Sever'",
                        "flyerRefresh" to "'lidl',1,2,0,NULL,NULL,NULL,1",
                        "flyerBranchRefresh" to "'lidl','',2,NULL,NULL,1",
                        "flyerCache" to "'lidl','','f','Test','2026-01-01','2026-02-01',NULL,NULL,'t',1,1,1,0,NULL",
                        "flyerPageCache" to "'lidl','','f',1,'{}','Text',NULL,0,1,NULL",
                        "flyerItemCache" to "'lidl','','f','t',1,0,'[]'",
                        "flyerItemLimit" to "'lidl','','f','1t','2026-01-01'",
                    )
                    extra.forEach { (table, values) -> sql("INSERT INTO $table VALUES ($values)") }
                    tables = (tables.keys + extra.keys).associateWith { table ->
                        driver.executeQuery(null, "PRAGMA table_info($table)", { cursor ->
                            var count = 0
                            while (cursor.next().value) count++
                            app.cash.sqldelight.db.QueryResult.Value(count)
                        }, 0).value
                    }
                }
                if (startVersion == 8L) {
                    sql("UPDATE card SET note = 'původní', barcodeEncoding = 'UTF-8', favorite = 1, position = 12")
                    tables = tables + ("card" to 19)
                }
                if (checkUsage) {
                    sql("UPDATE card SET lastUsedAt = 5, customerNumber = 'C-001', position = 12")
                    for ((removed, lastUse) in listOf("NULL" to "NULL", "6" to "5")) {
                        val id = kotlin.uuid.Uuid.random()
                        sql("INSERT INTO card(id,createdAt,updatedAt,deletedAt,rev,storeId,number,barcodeFormat,barcodeValue,lastUsedAt) " +
                            "VALUES ('$id',2,6,$removed,4,'$store','002','NONE','002',$lastUse)")
                    }
                    tables = tables + ("card" to 20)
                }
                if (startVersion == 12L) {
                    sql("UPDATE shoppingList SET branchId = '001', kind = 'STORE', storeId = '$store', date = NULL")
                    tables = tables + ("shoppingList" to 11)
                }
                val before = tables.mapValues { (table, count) -> rows(table, count) }
                if (checkUsage) {
                    NakupyDatabase.Schema.migrate(driver, startVersion, 10)
                    assertEquals(before, tables.mapValues { (table, count) -> rows(table, count) })
                    NakupyDatabase.Schema.migrate(driver, 10, NakupyDatabase.Schema.version)
                } else NakupyDatabase.Schema.migrate(driver, startVersion, NakupyDatabase.Schema.version)
                for (table in listOf("chainBranch", "flyerRefresh", "flyerBranchRefresh", "flyerCache", "flyerPageCache", "flyerItemCache", "flyerItemLimit",
                    "watchTerm", "watchTermState", "watchChain", "watchFlyer", "watchHit", "watchBudget", "watchCatalog", "watchProgress")) {
                    val count = driver.executeQuery(null, "SELECT count(*) FROM $table", { cursor ->
                        cursor.next()
                        app.cash.sqldelight.db.QueryResult.Value(cursor.getLong(0))
                    }, 0).value
                    assertEquals(if (startVersion == 7L && table in tables) 1L else 0L, count, table)
                }
                assertEquals(before, tables.mapValues { (table, count) -> rows(table, count) })

                val repo = ShoppingRepository(driver, Clock.System)
                if (checkUsage) {
                    assertEquals(mapOf(card.toString() to 1L), repo.usageCounts())
                    assertEquals("C-001", repo.cards().single { it.id == card }.customerNumber)
                } else assertNull(repo.cards().single().customerNumber)
                // M7 (11)
                if (startVersion == 7L) {
                    val migrated = kotlin.test.assertNotNull(repo.flyers.flyer(cz.cartkit.shared.flyer.FlyerKey("lidl", "", "f")))
                    assertNull(migrated.cover)
                    val reminder = repo.reminders().single()
                    assertEquals(33L, reminder.days)
                    assertEquals(store, reminder.storeId)
                } else assertEquals(emptyList(), repo.reminders(includeDeleted = true))
                val foreignKeys = driver.executeQuery(null, "PRAGMA foreign_keys", { cursor ->
                    cursor.next()
                    app.cash.sqldelight.db.QueryResult.Value(cursor.getLong(0))
                }, 0).value
                assertEquals(1L, foreignKeys)
                for (text in listOf("", "a".repeat(61))) {
                    kotlin.test.assertFailsWith<java.sql.SQLException> {
                        sql("INSERT INTO watchTerm VALUES ('$store',1,1,NULL,1,'$text','',1)")
                    }
                }
                kotlin.test.assertFailsWith<java.sql.SQLException> {
                    sql("INSERT INTO watchHit(termId,chainId,branchId,flyerId,hitKey,source,label,validFrom," +
                        "validTo,firstSeenAt,baseline) VALUES ('missing','lidl','','f','p:1','PAGE_TEXT','strana 1'," +
                        "'2026-01-01','2026-02-01',0,1)")
                }
                assertEquals(false, repo.shoppingList(list)?.template)
                assertNull(repo.shoppingList(list)?.budgetMinor)
                assertEquals(emptyList(), repo.templates())
                repo.snapshot().validate()
                val row = repo.itemsForList(list).single()
                assertEquals(item, row.id)
                assertEquals(path, row.photoPath)
                assertNull(row.flyerChainId)
                assertNull(row.flyerBranchId)
                assertNull(row.offerPriceMinor)
                assertNull(row.offerValidTo)
                assertEquals(7L, repo.editListItem(item, row) { it.copy(note = "Nová") }.rev)
            }
        } finally { java.nio.file.Files.deleteIfExists(copy.toPath()) }
    }

    // M7 (11)
    @Test fun versionFivePreservesEveryTableAndStartsWithoutReminders() {
        val relative = "src/commonMain/sqldelight/1.db"
        val original = listOf(java.io.File(relative), java.io.File("shared", relative)).first { it.isFile }
        val copy = java.nio.file.Files.createTempFile("reminder-migration-", ".db").toFile()
        try {
            original.copyTo(copy, overwrite = true)
            val url = "jdbc:sqlite:" + copy.absolutePath
            JdbcSqliteDriver(url).use { NakupyDatabase.Schema.migrate(it, 1, 5) }
            java.sql.DriverManager.getConnection(url).use { db ->
                db.createStatement().use { sql ->
                    sql.execute("PRAGMA foreign_keys = ON")
                    val rows = mapOf(
                        "store" to "'s',1,2,NULL,2,'U lípy',NULL,42,1,1,NULL,NULL",
                        "card" to "'c',1,2,NULL,2,'s','1','NONE','1',NULL,NULL,NULL,NULL,NULL,0,1,NULL,'AUTO',NULL",
                        "shoppingList" to "'l',1,2,NULL,2,'Nákup','STORE','s',NULL,0",
                        "listItem" to "'i',1,2,NULL,2,'l','Čaj',NULL,NULL,NULL,NULL,0,1,'MANUAL',NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL",
                        "logoCache" to "'test',NULL,1,0,0",
                        "restoreGeneration" to "'generation'",
                        "chainBranch" to "'b',1,2,NULL,1,'test','01','Sever'",
                        "flyerRefresh" to "'test',1,2,0,NULL,NULL,NULL,1",
                        "flyerBranchRefresh" to "'test','01',2,NULL,NULL,1",
                        "flyerCache" to "'test','01','f','Test','2026-01-01','2026-01-02',NULL,NULL,NULL,1,1,1,0",
                        "flyerPageCache" to "'test','01','f',1,'[]',NULL,NULL,0,1,NULL",
                    )
                    rows.forEach { (table, values) -> sql.execute("INSERT INTO $table VALUES ($values)") }
                    val oldColumns = rows.keys.associateWith { table ->
                        sql.executeQuery("PRAGMA table_info($table)").use { cursor ->
                            buildList { while (cursor.next()) add(cursor.getString("name")) }.joinToString(",")
                        }
                    }
                    fun snapshot() = rows.keys.associateWith { table ->
                        sql.executeQuery("SELECT ${oldColumns.getValue(table)} FROM $table").use { cursor ->
                            buildList { while (cursor.next()) add((1..cursor.metaData.columnCount).map(cursor::getString)) }
                        }
                    }
                    val before = snapshot()
                    JdbcSqliteDriver(url).use { NakupyDatabase.Schema.migrate(it, 5, NakupyDatabase.Schema.version) }
                    assertEquals(before, snapshot())
                    sql.executeQuery("SELECT itemsAttemptedAt FROM flyerCache").use { row ->
                        kotlin.test.assertTrue(row.next())
                        assertNull(row.getString("itemsAttemptedAt"))
                    }
                    sql.executeQuery("SELECT count(*) FROM flyerItemLimit").use { count ->
                        kotlin.test.assertTrue(count.next())
                        assertEquals(0, count.getInt(1))
                    }
                    sql.executeQuery("SELECT count(*) FROM reminder").use { count ->
                        kotlin.test.assertTrue(count.next())
                        assertEquals(0, count.getInt(1))
                    }
                    for ((days, minute, store) in listOf(Triple(0, 0, "s"), Triple(128, 0, "s"),
                        Triple(1, -1, "s"), Triple(1, 1440, "s"), Triple(1, 0, "missing"))) {
                        kotlin.test.assertFailsWith<java.sql.SQLException> {
                            sql.execute("INSERT INTO reminder VALUES ('r',1,1,NULL,1,'$store',$days,$minute,1)")
                        }
                    }
                    sql.execute("INSERT INTO reminder VALUES ('r',1,1,NULL,1,'s',127,1439,1)")
                }
            }
        } finally { java.nio.file.Files.deleteIfExists(copy.toPath()) }
    }

    @Test fun reviewedSourcesHaveCleanWhitespace() {
        val paths = listOf("src/jvmTest/kotlin/cz/cartkit/shared/MigrationTest.kt",
            "src/jvmAndroidMain/kotlin/cz/cartkit/shared/backup/SafeArchive.kt")
        val cwd = java.io.File(".").canonicalFile
        val module = if (cwd.resolve(paths.first()).isFile) cwd else cwd.resolve("shared")
        for (path in paths) {
            val lines = module.resolve(path).readLines()
            kotlin.test.assertTrue(lines.last().isNotBlank(), "$path: blank line at EOF")
            lines.forEachIndexed { index, line ->
                assertEquals(line.trimEnd(), line, "$path:${index + 1}")
            }
        }
    }

    @Test fun versionOneRowsSurviveMigration() {
        JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).use { driver ->
            // SQLite DDL from M0 b192295. SQLDelight type annotations are omitted.
            val original = """
                CREATE TABLE store (
                    id TEXT NOT NULL PRIMARY KEY,
                    createdAt INTEGER NOT NULL,
                    updatedAt INTEGER NOT NULL,
                    deletedAt INTEGER,
                    rev INTEGER NOT NULL,
                    name TEXT NOT NULL,
                    chainId TEXT,
                    colorArgb INTEGER NOT NULL,
                    position INTEGER NOT NULL,
                    favorite INTEGER NOT NULL,
                    latitude REAL,
                    longitude REAL,
                    CHECK ((latitude IS NULL) = (longitude IS NULL))
                );

                CREATE TABLE card (
                    id TEXT NOT NULL PRIMARY KEY,
                    createdAt INTEGER NOT NULL,
                    updatedAt INTEGER NOT NULL,
                    deletedAt INTEGER,
                    rev INTEGER NOT NULL,
                    storeId TEXT NOT NULL REFERENCES store(id),
                    number TEXT NOT NULL,
                    barcodeFormat TEXT NOT NULL,
                    barcodeValue TEXT NOT NULL,
                    note TEXT,
                    frontPhotoPath TEXT,
                    backPhotoPath TEXT,
                    lastUsedAt INTEGER,
                    validUntil TEXT
                );

                CREATE TABLE shoppingList (
                    id TEXT NOT NULL PRIMARY KEY,
                    createdAt INTEGER NOT NULL,
                    updatedAt INTEGER NOT NULL,
                    deletedAt INTEGER,
                    rev INTEGER NOT NULL,
                    name TEXT NOT NULL,
                    kind TEXT NOT NULL,
                    storeId TEXT REFERENCES store(id),
                    date TEXT,
                    archived INTEGER NOT NULL
                );

                CREATE TABLE listItem (
                    id TEXT NOT NULL PRIMARY KEY,
                    createdAt INTEGER NOT NULL,
                    updatedAt INTEGER NOT NULL,
                    deletedAt INTEGER,
                    rev INTEGER NOT NULL,
                    listId TEXT NOT NULL REFERENCES shoppingList(id),
                    text TEXT NOT NULL,
                    quantity TEXT,
                    unit TEXT,
                    category TEXT,
                    note TEXT,
                    checked INTEGER NOT NULL,
                    position INTEGER NOT NULL,
                    source TEXT NOT NULL,
                    flyerId TEXT,
                    flyerPage INTEGER,
                    cropLeft REAL,
                    cropTop REAL,
                    cropRight REAL,
                    cropBottom REAL,
                    photoPath TEXT,
                    thumbnailPath TEXT,
                    photoSha256 TEXT,
                    photoSource TEXT,
                    CHECK ((photoPath IS NULL) = (thumbnailPath IS NULL) AND (photoPath IS NULL) = (photoSha256 IS NULL) AND (photoPath IS NULL) = (photoSource IS NULL))
                );

                CREATE INDEX card_storeId ON card(storeId);
                CREATE INDEX shoppingList_storeId ON shoppingList(storeId);
                CREATE INDEX listItem_listId ON listItem(listId);
            """.trimIndent()
            original.split(';').filter { it.isNotBlank() }.forEach { driver.execute(null, it, 0) }
            val ids = (1..4).map { "00000000-0000-4000-8000-00000000000$it" }
            driver.execute(null, "INSERT INTO store VALUES ('${ids[0]}',1,5,NULL,3,'U Lípy',NULL,42,1,1,NULL,NULL)", 0)
            driver.execute(null, "INSERT INTO card VALUES ('${ids[1]}',2,6,NULL,4,'${ids[0]}','001','CODE_128','ABC','note',NULL,NULL,3,'2030-01-03')", 0)
            driver.execute(null, "INSERT INTO shoppingList VALUES ('${ids[2]}',3,7,NULL,5,'List','STORE','${ids[0]}',NULL,1)", 0)
            driver.execute(null, "INSERT INTO listItem (id,createdAt,updatedAt,deletedAt,rev,listId,text,checked,position,source) VALUES ('${ids[3]}',4,8,8,6,'${ids[2]}','Tea',1,2,'MANUAL')", 0)
            NakupyDatabase.Schema.migrate(driver, 1, 3)
            val db = ShoppingRepository(driver, Clock.System)
            val count = driver.executeQuery(null, "SELECT count(*) FROM logoCache", { cursor ->
                cursor.next()
                app.cash.sqldelight.db.QueryResult.Value(cursor.getLong(0))
            }, 0).value
            assertEquals(0L, count)
            driver.execute(null, "INSERT INTO logoCache VALUES ('test', 'logos/test.png', 12345, 2)", 0)
            NakupyDatabase.Schema.migrate(driver, 3, 4)
            val preserved = driver.executeQuery(null, "SELECT path, nextAttemptAt, connectionFailures, notFoundStreak FROM logoCache WHERE chainId = 'test'", { row ->
                row.next()
                app.cash.sqldelight.db.QueryResult.Value(listOf(row.getString(0), row.getLong(1), row.getLong(2), row.getLong(3)))
            }, 0).value
            assertEquals(listOf("logos/test.png", 12345L, 2L, 0L), preserved)
            val s = db.stores(true).single()
            NakupyDatabase.Schema.migrate(driver, 4, NakupyDatabase.Schema.version)
            // The current card and list queries select columns added after version 4
            // (customerNumber in 8.sqm, branchId in 9.sqm).
            val c = db.cards(true).single()
            assertEquals(null, c.customerNumber)
            val l = db.shoppingLists(true).single()
            assertEquals(null, l.branchId)
            val i = db.listItems(true).single()
            assertEquals(ids, listOf(s.id, c.id, l.id, i.id).map { it.toString() })
            assertEquals(listOf(1L,2L,3L,4L), listOf(s.createdAt,c.createdAt,l.createdAt,i.createdAt))
            assertEquals(listOf(5L,6L,7L,8L), listOf(s.updatedAt,c.updatedAt,l.updatedAt,i.updatedAt))
            assertEquals(listOf(null,null,null,8L), listOf(s.deletedAt,c.deletedAt,l.deletedAt,i.deletedAt))
            assertEquals(listOf(3L,4L,5L,6L), listOf(s.rev,c.rev,l.rev,i.rev))
            assertEquals(s.id, c.storeId)
            assertEquals(s.id, l.storeId)
            assertEquals(l.id, i.listId)
            assertEquals("U Lípy", s.name)
            assertEquals(42L, s.colorArgb)
            assertEquals(true, s.favorite)
            assertEquals("001", c.number)
            assertEquals("CODE_128", c.barcodeFormat)
            assertEquals("ABC", c.barcodeValue)
            assertEquals("note", c.note)
            assertEquals("2030-01-03", c.validUntil)
            assertEquals(3L, c.lastUsedAt)
            assertEquals(ListKind.STORE, l.kind)
            assertEquals(true, l.archived)
            assertEquals("Tea", i.text)
            assertEquals(true, i.checked)
            assertEquals(2L, i.position)
            assertEquals(ItemSource.MANUAL, i.source)
            assertEquals(false, c.favorite)
            assertEquals(0L, c.position)
            assertEquals("AUTO", c.tileStyle)
            assertNull(c.barcodeEncoding)
            assertNull(c.customImagePath)
        }
    }
}
