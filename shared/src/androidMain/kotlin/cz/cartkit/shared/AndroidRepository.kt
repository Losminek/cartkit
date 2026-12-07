package cz.cartkit.shared

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import cz.cartkit.shared.db.NakupyDatabase
import kotlin.time.Clock

/** Open once per application. Repository operations are synchronous and belong on an IO dispatcher. */
fun openShoppingRepository(context: Context, clock: Clock = Clock.System, name: String? = "nakupy.db"): ShoppingRepository {
    val driver = AndroidSqliteDriver(
        schema = NakupyDatabase.Schema,
        context = context.applicationContext,
        name = name,
        callback = object : AndroidSqliteDriver.Callback(NakupyDatabase.Schema) {
            override fun onConfigure(db: SupportSQLiteDatabase) {
                super.onConfigure(db)
                db.setForeignKeyConstraintsEnabled(true)
            }
        },
    )
    return try {
        ShoppingRepository(driver, clock).also { it.scrubTombstones(clock.now().toEpochMilliseconds()) }
    } catch (e: Exception) {
        driver.close()
        throw e
    }
}
