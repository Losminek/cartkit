package cz.cartkit.app

import android.os.Parcel
import android.os.Parcelable
import cz.cartkit.app.lists.widget.OPEN_LIST
import cz.cartkit.app.nav.*
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.uuid.Uuid
import org.testng.annotations.DataProvider
import org.testng.annotations.Test

class AppTargetsTest {
    private val id = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
    private val parcel = object : Parcelable {
        override fun describeContents() = 0
        override fun writeToParcel(dest: Parcel, flags: Int) = Unit
    }

    @Test fun onlyCardIdIsRead() {
        val extras = mapOf(CARD_ID to id, "quickAdd" to true)
        val keys = mutableListOf<String>()
        assertEquals(AppTarget.Card(Uuid.parse(id)), appTarget(OPEN_CARD) { keys += it; extras[it] })
        assertEquals(listOf(CARD_ID), keys)
    }

    @DataProvider fun invalidIds() = listOf(id.uppercase(), id.replace("-", ""), id + "0", "", null, 42, parcel)
        .map { arrayOf<Any?>(it) }.toTypedArray()

    @Test(dataProvider = "invalidIds") fun invalidCardGoesToGrid(value: Any?) {
        assertEquals(AppTarget.Card(null), appTarget(OPEN_CARD) { value })
    }

    @Test fun brokenParcelGoesToGrid() {
        assertEquals(AppTarget.Card(null), appTarget(OPEN_CARD) { throw IllegalStateException() })
    }

    @Test fun otherTargetsNeverReadExtras() {
        fun target(action: String?) = appTarget(action) { throw AssertionError(it) }
        assertEquals(AppTarget.List, target(OPEN_LIST))
        assertEquals(AppTarget.NewList, target(NEW_LIST))
        assertEquals(AppTarget.AddCard, target(ADD_CARD))
        assertEquals(AppTarget.QuickCard, target(OPEN_QUICK_CARD))
        assertNull(target(null))
        assertNull(target("foreign"))
    }
}
