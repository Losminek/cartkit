package cz.cartkit.app.lists

import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.view.View
import android.widget.AbsListView
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.view.allViews
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.compose
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import cz.cartkit.app.MainActivity
import cz.cartkit.app.R
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.lists.widget.*
import cz.cartkit.shared.ListKind
import cz.cartkit.shared.model.ShoppingList
import kotlin.coroutines.CoroutineContext
import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import java.util.concurrent.ConcurrentLinkedQueue

@RunWith(AndroidJUnit4::class)
class ListWidgetTest {
    private val tasks = ConcurrentLinkedQueue<Runnable>()
    private val scope = CoroutineScope(SupervisorJob() + object : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) { tasks.add(block) }
    })
    private var draws = 0
    private val updates = WidgetUpdates(scope) { draws++ }
    private lateinit var list: ShoppingList
    private val storage = ListStorageRule(updates) { repo ->
        list = repo.createShoppingList("Výlet")
        repo.createListItem(list.id, "Čaj")
    }
    private val ui = createAndroidComposeRule<MainActivity>()
    @get:Rule val rules: TestRule = RuleChain.outerRule(storage).around(ui)
    @After fun finishQueue() { scope.cancel(); drain() }
    private fun drain() { while (true) (tasks.poll() ?: return).run() }

    @Test fun newTargetWritesOnceAndDuplicatePreservesRevision() {
        synchronized(CardStorage) {
            val repo = storage.repo
            val row = repo.itemsForList(list.id).single()
            val tap = ItemTap(1, list.id, row.id, true)
            assertFalse(applyTap(repo, tap, Uuid.random()))
            assertTrue(applyTap(repo, tap, list.id))
            val after = repo.listItem(row.id)!!
            assertTrue(after.checked)
            assertEquals(row.rev + 1, after.rev)
            assertFalse(applyTap(repo, tap, list.id))
            assertEquals(after, repo.listItem(row.id))
        }
    }

    @Test fun compactWidgetMeasuresTitleCollectionAndSeparateAddTarget() {
        val context = ui.activity
        val widget = ListWidget()
        val boundWidget = object : GlanceAppWidget() {
            override val sizeMode = widget.sizeMode
            override suspend fun provideGlance(context: Context, id: GlanceId) {
                val key = GlanceAppWidgetManager(context).getAppWidgetId(id).toString()
                val prefs = bindings(context)
                // compose() supplies a private, synthetic widget ID.
                prefs.edit().putString(key, list.id.toString()).apply()
                try { widget.provideGlance(context, id) }
                finally { prefs.edit().remove(key).apply() }
            }
        }
        fun px(dp: Int) = (dp * context.resources.displayMetrics.density).roundToInt()
        for (width in listOf(64, 96, 110)) {
            val remote = runBlocking { boundWidget.compose(context, size = DpSize(width.dp, 110.dp)) }
            ui.runOnIdle {
                val host = FrameLayout(context)
                host.addView(remote.apply(context, host))
                host.measure(View.MeasureSpec.makeMeasureSpec(px(width), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(px(110), View.MeasureSpec.EXACTLY))
                host.layout(0, 0, host.measuredWidth, host.measuredHeight)
                val title = host.allViews.filterIsInstance<TextView>().single { list.name.contentEquals(it.text) }
                fun target(view: View) = generateSequence(view) { it.parent as? View }.first { it.isClickable }
                val titleTarget = target(title)
                assertTrue(titleTarget.width >= px(48) && titleTarget.height >= px(48))
                fun top(view: View) = Rect(0, 0, view.width, view.height).also {
                    host.offsetDescendantRectToMyCoords(view, it)
                }.top
                val rows = host.allViews.filterIsInstance<AbsListView>().single()
                assertTrue(rows.height >= px(48))
                if (width < 110) {
                    // At 64 and 96 dp Add is the first LazyColumn item. This FrameLayout
                    // does not bind the RemoteViews adapter. Only the viewport is measured here.
                    // Measuring or tapping Add itself requires a bound widget host.
                    assertTrue(titleTarget.width >= px(width - 12) - 1)
                    assertTrue(top(rows) >= top(titleTarget) + titleTarget.height)
                } else {
                    val label = context.getString(R.string.widget_add)
                    val add = host.allViews.single { it.contentDescription?.toString() == label }
                    val addTarget = target(add)
                    assertTrue(addTarget.width >= px(48) && addTarget.height >= px(48))
                    assertEquals(top(titleTarget), top(addTarget))
                }
            }
        }
    }

    @Test fun drawingLimitsVisibleRowsAndTracksArchiveAndDeletion() {
        val app = ui.activity.application
        synchronized(CardStorage) {
            val repo = storage.repo
            val template = repo.saveAsTemplate(list, "Šablona") { _, _ -> null }
            assertNull(widgetDrawing(app, repo, template.id).list)
            val checked = repo.itemsForList(list.id).single()
            repo.setItemChecked(list.id, checked.id, true)
            val added = (1..101).map { repo.createListItem(list.id, "Čaj $it") }
            assertNull(widgetDrawing(app, repo, null).selected)
            val shown = widgetDrawing(app, repo, list.id)
            assertEquals(101, shown.remaining)
            assertEquals(added.take(100), shown.rows)
            repo.setArchived(list, true)
            val archived = widgetDrawing(app, repo, list.id)
            assertTrue(archived.list!!.archived)
            assertTrue(archived.rows.isEmpty())
            repo.deleteShoppingList(list.id)
            val missing = widgetDrawing(app, repo, list.id)
            assertNull(missing.list)
            assertEquals(list.id, missing.selected)
        }
    }

    @Test fun finishingAStoreTripRequestsAWidgetRedraw() {
        val app = ui.activity.application
        synchronized(CardStorage) {
            val repo = CardStorage.repository(app)
            val store = repo.createStore("U Lípy", 42)
            val shopping = repo.createShoppingList("Víkend", ListKind.STORE, store.id)
            val row = repo.createListItem(shopping.id, "Čaj")
            drain()
            val before = draws
            assertTrue(repo.setItemChecked(shopping.id, row.id, true))
            drain()
            assertEquals(before, draws)
            repo.setArchived(shopping, true)
            drain()
            assertEquals(before + 1, draws)
        }
    }

    @Test fun changedCoalescesPendingRedraws() {
        drain()
        val before = draws
        synchronized(CardStorage) { repeat(6) { CardStorage.changed() } }
        drain()
        assertEquals(before + 1, draws)
        CardStorage.changed()
        drain()
        assertEquals(before + 2, draws)
    }

    private fun open(id: Uuid, add: Boolean) {
        ui.runOnIdle {
            ui.activity.startActivity(Intent(ui.activity, MainActivity::class.java).setAction(OPEN_LIST)
                .putExtra("listId", id.toString()).putExtra("quickAdd", add))
        }
    }

    @Test fun quickAddFocusesAndDeletedTargetOpensOverviewWithoutWrites() {
        open(list.id, true)
        val field = hasSetTextAction() and hasContentDescription(ui.activity.getString(R.string.item_input))
        ui.waitUntil(10_000) { ui.onAllNodes(field and isFocused()).fetchSemanticsNodes().isNotEmpty() }
        val before = synchronized(CardStorage) {
            storage.repo.deleteShoppingList(list.id)
            CardStorage.changed()
            storage.repo.snapshot()
        }
        ui.onNode(hasText(ui.activity.getString(R.string.cards)) and hasClickAction()).performClick()
        open(list.id, false)
        val newList = ui.activity.getString(R.string.list_new)
        ui.waitUntil(10_000) { ui.onAllNodesWithText(newList).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(before, storage.repo.snapshot())
    }
}
