package cz.cartkit.app

import android.app.Application
import androidx.test.platform.app.InstrumentationRegistry
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.lists.ListStorageRule
import cz.cartkit.app.recipes.Recipes
import cz.cartkit.shared.flyer.FlyerRefresher
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.LockSupport
import org.junit.Assert.fail
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runners.model.Statement

class RecipesLockOrderTest {
    private val storage = ListStorageRule()

    // Při skutečném uváznutí by i finally v ListStorageRule čekalo na CardStorage.
    // Vlákno JUnit proto čeká s limitem na celé pravidlo včetně jeho úklidu.
    @get:Rule val boundedStorage = TestRule { test, description ->
        object : Statement() {
            override fun evaluate() {
                val owner = Worker(description.methodName) { storage.apply(test, description).evaluate() }
                owner.start()
                owner.finish("Vlákno A dokončí ${description.methodName} a uvolní úložiště", 10_000)
            }
        }
    }

    private fun recipes(): Recipes {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        return Recipes(app, storage.root, isolatedRepo = null)
    }

    @Test fun coldFlyersAndBundlesCompleteWithOneService() {
        val recipes = recipes()
        // Před prvním flyers() připravíme jen sadu. B pak na starém kódu čeká přímo na úložiště.
        checkNotNull(recipes.bundles())
        var fromB: FlyerRefresher? = null
        val enteringFlyers = CountDownLatch(1)
        val b = Worker("B-cold-flyers") {
            enteringFlyers.countDown()
            fromB = checkNotNull(recipes.flyers())
        }
        val fromA = synchronized(CardStorage) {
            b.start()
            assertTrue("B musí zahájit volání flyers()", enteringFlyers.await(5, TimeUnit.SECONDS))
            val start = System.nanoTime()
            while (b.isAlive && b.state != Thread.State.BLOCKED) {
                assertTrue("B musí vstoupit do flyers() a čekat na monitor nebo skončit",
                    System.nanoTime() - start < TimeUnit.SECONDS.toNanos(5))
                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1))
            }
            checkNotNull(recipes.bundles())
            // B již vstoupilo do první inicializace. A může reentrantně získat repozitář a publikovat službu.
            checkNotNull(recipes.flyers())
        }
        b.finish("B dokončí souběžné první flyers()")
        assertSame(fromA, fromB)
        assertSame(fromA, recipes.flyers())
    }

    @Test fun publishedFlyersReturnWhileStorageIsLocked() {
        val recipes = recipes()
        val published = checkNotNull(recipes.flyers())
        val reader = Worker("B-warm-flyers") { assertSame(published, recipes.flyers()) }
        synchronized(CardStorage) {
            reader.start()
            reader.finish("B vrátí publikovanou službu, zatímco A drží CardStorage")
        }
    }

    private class Worker(name: String, private val action: () -> Unit) : Thread(name) {
        private var failure: Throwable? = null
        init { isDaemon = true }

        override fun run() {
            try { action() } catch (t: Throwable) { failure = t }
        }

        fun finish(step: String, timeoutMs: Long = 5_000) {
            join(timeoutMs)
            if (isAlive) fail("$step (limit ${timeoutMs} ms, stav $state)\n${stackTrace.joinToString("\n")}")
            failure?.let { throw it }
        }
    }
}
