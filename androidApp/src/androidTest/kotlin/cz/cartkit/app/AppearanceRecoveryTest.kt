package cz.cartkit.app

import android.app.Application
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class AppearanceRecoveryTest {
    private class RecoveringStore : DataStore<Preferences> {
        val attempts = AtomicInteger()
        val saved = MutableStateFlow(preferencesOf(stringPreferencesKey("palette") to Palette.ORCHID.name))
        override val data = flow {
            if (attempts.incrementAndGet() <= 4) throw IOException("offline")
            emitAll(saved)
        }

        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
            transform(saved.value).also { saved.value = it }
    }

    private fun recover(write: Boolean) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val store = RecoveringStore()
        val owner = ViewModelStore()
        val app = instrumentation.targetContext.applicationContext as Application
        lateinit var model: AppearanceViewModel
        instrumentation.runOnMainSync {
            model = ViewModelProvider.create(owner, viewModelFactory {
                initializer { AppearanceViewModel(app, store, 0L) }
            })[AppearanceViewModel::class]
        }
        try {
            runBlocking {
                withTimeout(5_000) {
                    val failed = model.appearance.filterNotNull().first { it.ioError }
                    assertFalse(failed.logos)
                    assertEquals(4, store.attempts.get())
                    instrumentation.runOnMainSync {
                        if (write) model.setPalette(Palette.OCEAN) else model.retryFailedRead()
                    }
                    val result = model.appearance.filterNotNull().first { !it.ioError }
                    assertEquals(if (write) Palette.OCEAN else Palette.ORCHID, result.palette)
                    assertTrue(result.logos)
                    assertEquals(5, store.attempts.get())
                }
            }
        } finally { instrumentation.runOnMainSync { owner.clear() } }
    }

    @Test fun successfulWriteRestartsExhaustedSubscription() = recover(write = true)
    @Test fun foregroundRestartsExhaustedSubscription() = recover(write = false)
}
