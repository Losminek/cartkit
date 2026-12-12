package cz.cartkit.app

import android.content.Intent
import cz.cartkit.app.lists.IncomingList
import cz.cartkit.app.lists.activityInput
import cz.cartkit.app.lists.widget.*
import cz.cartkit.shared.ItemSource
import cz.cartkit.shared.ListKind
import cz.cartkit.shared.model.ListItem
import cz.cartkit.shared.model.ShoppingList
import kotlin.test.*
import kotlin.uuid.Uuid
import org.testng.annotations.DataProvider
import org.testng.annotations.Test

class ListWidgetActionsTest {
    private val id = Uuid.random()
    private val list = ShoppingList(id, 1, 1, null, 1, "Výlet", ListKind.FREE, null, null, false, null, template = false, budgetMinor = null)
    private val item = ListItem(id = Uuid.random(), createdAt = 1, updatedAt = 1, deletedAt = null, rev = 1,
        listId = id, text = "Čaj", quantity = null, unit = null, category = null, note = null,
        checked = false, position = 1, source = ItemSource.MANUAL, flyerId = null, flyerPage = null,
        flyerChainId = null, flyerBranchId = null, offerPriceMinor = null, offerValidTo = null,
        cropLeft = null, cropTop = null, cropRight = null, cropBottom = null, photoPath = null,
        thumbnailPath = null, photoSha256 = null, photoSource = null)
    private val tap = ItemTap(17, id, item.id, true)

    @Test fun distinctInnerBroadcastForEachTarget() {
        val taps = listOf(tap, tap.copy(widget = 18), tap.copy(list = Uuid.random()),
            tap.copy(item = Uuid.random()), tap.copy(checked = false))
        assertEquals(taps.size, taps.map { it.uri() }.distinct().size)
        for (target in taps) {
            assertEquals(target, ItemTap.parse(target.uri()))
            assertEquals(target.uri(), target.copy().uri())
        }
    }

    @Test fun distinctLinksOutsideCollection() {
        val links = listOf(id, Uuid.random(), null).flatMap { selected ->
            listOf(17, 18).flatMap { widget -> WidgetLink.entries.map { widgetLink(widget, selected, it) } }
        }
        assertEquals(links.size, links.distinct().size)
        assertEquals(widgetLink(17, id, WidgetLink.ADD), widgetLink(17, id, WidgetLink.ADD))
    }

    @DataProvider fun invalidUris() = listOf(null, "", tap.uri().replace(id.toString(), ""),
        tap.uri().replace(item.id.toString(), "bad"), tap.uri().dropLast(2), tap.uri().dropLast(1) + "2",
        tap.uri().replace("/17/", "/0/"), tap.uri() + "?target=0").map { arrayOf(it) }.toTypedArray()

    @Test(dataProvider = "invalidUris") fun refusesMalformedInnerUri(uri: String?) {
        assertNull(ItemTap.parse(uri))
    }

    @Test fun currentBindingAllowsOnlyNewTarget() {
        assertTrue(acceptsTap(tap, id, list, item))
        assertTrue(acceptsTap(tap.copy(checked = false), id, list, item.copy(checked = true)))
    }
    @Test fun unconfiguredWidget() { assertFalse(acceptsTap(tap, null, list, item)) }
    @Test fun reconfiguredWidget() { assertFalse(acceptsTap(tap, Uuid.random(), list, item)) }
    @Test fun movedItem() { assertFalse(acceptsTap(tap, id, list, item.copy(listId = Uuid.random()))) }
    @Test fun missingItem() { assertFalse(acceptsTap(tap, id, list, null)) }
    @Test fun deletedItem() { assertFalse(acceptsTap(tap, id, list, item.copy(deletedAt = 2))) }
    @Test fun missingList() { assertFalse(acceptsTap(tap, id, null, item)) }
    @Test fun deletedList() { assertFalse(acceptsTap(tap, id, list.copy(deletedAt = 2), item)) }
    @Test fun archivedList() { assertFalse(acceptsTap(tap, id, list.copy(archived = true), item)) }
    @Test fun templateList() { assertFalse(acceptsTap(tap, id, list.copy(template = true, archived = true), item)) }
    @Test fun duplicatedDelivery() { assertFalse(acceptsTap(tap, id, list, item.copy(checked = true))) }

    @Test fun openIntentOnlyAcceptsCanonicalUuidAndBooleanFocus() {
        fun read(raw: Any?, focus: Any? = null) = activityInput(OPEN_LIST, null, { error("stream") }) {
            if (it == "listId") raw else focus
        }
        assertEquals(IncomingList.Open(id, true), read(id.toString(), true))
        assertEquals(IncomingList.Open(id), read(id.toString(), "true"))
        for (bad in listOf(null, "bad", 4, "AAAAAAAA-AAAA-4AAA-8AAA-AAAAAAAAAAAA")) {
            assertEquals(IncomingList.Open(null), read(bad, true))
        }
        assertEquals(IncomingList.None, activityInput(OPEN_LIST, null, { false }) { error("bad parcel") })
        assertEquals(IncomingList.None, activityInput(Intent.ACTION_VIEW, null, { false }) { error("unused") })
    }
}
