package cz.cartkit.app.flyers

import cz.cartkit.shared.flyer.*
import cz.cartkit.shared.ListKind
import cz.cartkit.shared.model.ShoppingList
import kotlin.uuid.Uuid
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.testng.annotations.Test

class FlyerViewerStateTest {
    @Test fun failedTargetReloadHidesStaleOptionsAndAllowsASecondLookup() {
        val list = ShoppingList(Uuid.random(), 1, 1, null, 1, "Košík", ListKind.FREE, null, null, false)
        val draft = OfferPreview(OfferSelection(null, null), "2026-12-10", listOf(list), list.id,
            "Čaj", "19,90", null, false)
        val failed = draft.withTargets(null)
        assertTrue(failed.targetsUnavailable)
        assertFalse(failed.targetMissing)
        assertTrue(failed.lists.isEmpty())
        val refreshed = failed.withTargets(emptyList())
        assertTrue(refreshed.targetMissing)
        assertFalse(refreshed.targetsUnavailable)
        assertEquals(draft, failed.withTargets(listOf(list)))
    }

    @Test fun replacementCollectorReceivesPendingActionsWithoutReloading() = runBlocking {
        val key = FlyerKey("lidl", "", "issue")
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val result = FlyerActions.Available(emptyList(), false)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        var calls = 0
        val model = FlyersViewModel(lazy { error("Unexpected service access") }, scope) {
            assertEquals(key, it)
            calls++
            entered.complete(Unit)
            release.await()
            result
        }
        try {
            model.bindViewer(key)
            model.openActions(key)
            withTimeout(5_000) { entered.await() }
            assertTrue(model.actions.first().loading)
            model.bindViewer(key)
            model.openActions(key)
            release.complete(Unit)
            val state = withTimeout(5_000) { model.actions.first { !it.loading } }
            assertEquals(result, state.result)
            assertTrue(state.visible)
            assertEquals(1, calls)
            model.closeViewer()
            assertEquals(ViewerActions(), model.actions.value)
        } finally { scope.cancel() }
    }

    @Test fun notificationsAreReadOnlyAndConsumedByTheEditor() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val model = FlyersViewModel(lazy { error("Unexpected service access") }, scope)
            val editor = model.editor
            assertFalse(editor.working is MutableStateFlow<*>)
            assertFalse(editor.added is MutableStateFlow<*>)
            assertFalse(editor.message is MutableStateFlow<*>)
            editor.selectionTooSmall()
            assertEquals(cz.cartkit.app.R.string.fs_small, editor.message.value)
            editor.consumeMessage()
            assertNull(editor.message.value)
        } finally { scope.cancel() }
    }

    @Test fun pageAndCropDimensionsRespectBothEdgesAndPixelBudget() {
        for ((w, h) in listOf(8192 to 1, 1 to 8192, 8000 to 5000)) assertTrue(cropSample(w, h) >= 1)
        for ((w, h) in listOf(8193 to 32, 32 to 8193, 8000 to 5001, 0 to 1, 1 to 0))
            assertFailsWith<IllegalArgumentException> { cropSample(w, h) }
    }

    @Test fun hotspotWindowsAreClippedAndDegenerateAreasAreDiscarded() {
        val item = FlyerItem("Test", null, null, null, null, 2)
        fun window(x: Double, y: Double, left: Double, top: Double, width: Double, height: Double) {
            val result = productSelection(item.copy(point = NormPoint(x, y)))
            val rect = assertNotNull(result.area)
            assertEquals(2, result.page)
            assertEquals(left, rect.left, 1e-9)
            assertEquals(top, rect.top, 1e-9)
            assertEquals(width, rect.width, 1e-9)
            assertEquals(height, rect.height, 1e-9)
        }
        window(.5, .5, .35, .39, .30, .22)
        window(0.0, 0.0, 0.0, 0.0, .15, .11)
        window(1.0, 1.0, .85, .89, .15, .11)
        val flat = item.copy(area = NormRect(.4, .4, .2, 0.0))
        assertNull(productSelection(flat).area)
        val point = NormPoint(.4, .4)
        assertEquals(productSelection(item.copy(point = point)).area, productSelection(flat.copy(point = point)).area)
    }
}
