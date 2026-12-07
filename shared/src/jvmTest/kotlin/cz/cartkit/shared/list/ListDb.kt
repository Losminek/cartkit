package cz.cartkit.shared.list

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import cz.cartkit.shared.ShoppingRepository
import cz.cartkit.shared.db.NakupyDatabase
import cz.cartkit.shared.model.ShoppingList
import java.util.Properties
import kotlin.time.Clock
import kotlin.time.Instant
import org.testng.annotations.AfterMethod
import org.testng.annotations.BeforeMethod

open class ListDb {
    protected var millis = 1_798_000_000_000L
    protected val clock = object : Clock { override fun now() = Instant.fromEpochMilliseconds(millis) }
    protected lateinit var driver: JdbcSqliteDriver
    protected lateinit var repo: ShoppingRepository
    protected lateinit var list: ShoppingList

    @BeforeMethod fun openListDb() {
        millis = 1_798_000_000_000L
        driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties().apply { setProperty("foreign_keys", "true") })
        NakupyDatabase.Schema.create(driver)
        repo = ShoppingRepository(driver, clock)
        list = repo.createShoppingList("Nákup")
    }

    @AfterMethod fun closeListDb() = driver.close()
}
