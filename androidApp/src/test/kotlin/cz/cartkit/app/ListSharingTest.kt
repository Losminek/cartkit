package cz.cartkit.app

import android.content.Intent
import cz.cartkit.app.lists.*
import cz.cartkit.shared.ItemSource
import cz.cartkit.shared.PhotoSource
import cz.cartkit.shared.list.ShareLimits
import cz.cartkit.shared.list.TextImport
import cz.cartkit.shared.list.importText
import cz.cartkit.shared.model.ListItem
import kotlin.test.*
import kotlin.uuid.Uuid
import org.testng.annotations.Test

class ListSharingTest {
    private fun send(value: Any?, mime: String? = "text/plain", stream: Boolean = false) =
        incomingList(Intent.ACTION_SEND, mime, { stream }, { value })

    @Test fun textAndCharSequenceBecomePlainText() {
        assertEquals(IncomingList.Text("Čaj"), send("Čaj"))
        assertEquals(IncomingList.Text("Čaj"), send(StringBuilder("Čaj")))
    }

    @Test fun missingTextAndWrongTypeAreIgnored() {
        assertEquals(IncomingList.None, send(null))
        assertEquals(IncomingList.None, send(42))
    }

    @Test fun otherMimeStreamAndActionAreIgnoredBeforeReadingText() {
        fun result(action: String, mime: String, stream: Boolean) =
            incomingList(action, mime, { stream }, { throw AssertionError("unexpected extra read") })
        assertEquals(IncomingList.None, result(Intent.ACTION_SEND, "image/jpeg", false))
        assertEquals(IncomingList.None, result(Intent.ACTION_SEND, "text/plain", true))
        assertEquals(IncomingList.None, result(Intent.ACTION_VIEW, "text/plain", false))
    }

    @Test fun textLimitIsInclusive() {
        val full = "a".repeat(ShareLimits.TEXT)
        assertEquals(IncomingList.Text(full), send(full))
        assertEquals(IncomingList.TooLong, send(full + "b"))
    }

    @Test fun unreadableExtrasAreIgnored() {
        assertEquals(IncomingList.None, incomingList(Intent.ACTION_SEND, "text/plain", { error("bad parcel") }, { "x" }))
        assertEquals(IncomingList.None, incomingList(Intent.ACTION_SEND, "text/plain", { false }, { error("bad parcel") }))
    }

    @Test fun activityDispatchLimitsChoiceToSingleShortExternalText() {
        fun text(input: String) = activityInput(Intent.ACTION_SEND, "text/plain", { false }) { input }
        assertEquals(IncomingList.Text("Čaj", offerItem = true), text("Čaj"))
        assertTrue(assertIs<IncomingList.Text>(text("a".repeat(120))).offerItem)
        assertEquals(IncomingList.Text("Čaj", offerItem = true), text("\u200b".repeat(150) + "Čaj\ufeff"))
        assertEquals(IncomingList.Text("\u200b\ufeff"), text("\u200b\ufeff"))
        for (long in listOf("a".repeat(121), "a\r\nb", "a\u2028b")) assertEquals(IncomingList.Text(long), text(long))
        assertEquals(IncomingList.InvalidImage, activityInput(Intent.ACTION_SEND, "image/png", { true }) { "file://fake" })
        assertEquals(IncomingList.None, activityInput(Intent.ACTION_SEND_MULTIPLE, "image/png", { true }) { error("unused") })
    }

    @Test fun boundedImageStreamRequiresMatchingMimeAndSignature() {
        val png = byteArrayOf(137.toByte(), 80, 78, 71, 13, 10, 26, 10) + ByteArray(72)
        assertContentEquals(png, sharedImageBytes(png.inputStream(), "image/png", limit = png.size))
        for (mime in listOf("image/jpeg", "image/gif", null))
            assertFailsWith<IllegalArgumentException> { sharedImageBytes(png.inputStream(), mime) }
        assertFailsWith<IllegalArgumentException> { sharedImageBytes("invalid".byteInputStream(), "image/png") }
        assertFailsWith<IllegalArgumentException> { sharedImageBytes(png.inputStream(), "image/png", limit = png.size - 1) }
    }

    @Test fun emptyTextHasNoPreview() {
        val incoming = assertIs<IncomingList.Text>(send(" \r\n\t"))
        assertEquals(TextImport.Empty, importText(incoming.value))
    }

    private val id = Uuid.random()
    private val path = "items/$id/item-${Uuid.random()}.jpg"
    private val row = ListItem(id = id, createdAt = 1, updatedAt = 1, deletedAt = null, rev = 1,
        listId = Uuid.random(), text = "Čaj", quantity = "1.5", unit = "kg", category = null, note = null,
        checked = true, position = 0, source = ItemSource.MANUAL, flyerId = null, flyerPage = null,
        flyerChainId = null, flyerBranchId = null, offerPriceMinor = null, offerValidTo = null,
        cropLeft = null, cropTop = null, cropRight = null, cropBottom = null, photoPath = path,
        thumbnailPath = path.removeSuffix(".jpg") + "-thumb.jpg", photoSha256 = "a".repeat(64), photoSource = PhotoSource.CAMERA)

    @Test fun shareLimitsMatchTheReceiverIncludingFormatting() {
        val item = row.copy(quantity = null, unit = null)
        val rows = List(500) { item.copy(id = Uuid.random(), position = it.toLong()) }
        val allowed = assertNotNull(planShare("A", rows, false, false))
        assertEquals(500, assertIs<TextImport.Ready>(importText(allowed.text)).preview.items.size)
        assertEquals(R.string.list_too_many_items, assertFailsWith<ShareLimit> {
            planShare("A", rows + item, false, true)
        }.resource)

        assertEquals(R.string.list_too_many_items, assertFailsWith<ShareLimit> {
            planShare("- Výlet", rows, false, false)
        }.resource)

        // 64 formatted lines, 7 UTF-16 units of prefix per line, plus one title unit.
        val full = rows.take(64).mapIndexed { index, r ->
            r.copy(text = "x".repeat(if (index == 0) 1016 else 1017))
        }
        val plan = assertNotNull(planShare("A", full, false, false))
        assertEquals(65_536, plan.text.length)
        assertEquals(64, assertIs<TextImport.Ready>(importText(plan.text)).preview.items.size)
        assertEquals(R.string.list_share_too_long, assertFailsWith<ShareLimit> {
            planShare("AA", full, false, false)
        }.resource)
    }

    @Test fun attachmentsExcludeFlyerCrops() {
        val flyer = row.copy(id = Uuid.random(), photoSource = PhotoSource.FLYER)
        val gallery = row.copy(id = Uuid.random(), photoSource = PhotoSource.GALLERY)
        assertEquals(Intent.ACTION_SEND, planShare("Test", listOf(flyer), false, true)?.action)
        val mixed = assertNotNull(planShare("Test", listOf(flyer, gallery, row), false, true))
        assertEquals(setOf(gallery.id, row.id), mixed.photos.map { it.owner }.toSet())
    }

    @Test fun plainShareAndAttachmentShareHaveExpectedActionMimeTextAndFiles() {
        val deleted = row.copy(id = Uuid.random(), deletedAt = 2)
        val rows = listOf(deleted, row)
        val expected = "Výlet\n- [x] 1,5 kg Čaj"
        val plain = assertNotNull(planShare("Výlet", rows, decimalComma = true, attach = false))
        assertEquals(SharePlan(expected, emptyList()), plain)
        assertEquals(Intent.ACTION_SEND, plain.action)
        assertEquals("text/plain", plain.mime)
        val attachment = SharedPhoto(id, requireNotNull(row.photoPath), requireNotNull(row.photoSha256))
        val attached = assertNotNull(planShare("Výlet", rows, decimalComma = true, attach = true))
        assertEquals(SharePlan(expected, listOf(attachment)), attached)
        assertEquals(Intent.ACTION_SEND_MULTIPLE, attached.action)
        assertEquals("image/jpeg", attached.mime)
        assertEquals(Intent.ACTION_SEND, planShare("Výlet", listOf(row.copy(photoPath = null, thumbnailPath = null, photoSha256 = null, photoSource = null)), false, true)?.action)
        assertNull(planShare("Výlet", listOf(deleted), true, false))
    }
}
