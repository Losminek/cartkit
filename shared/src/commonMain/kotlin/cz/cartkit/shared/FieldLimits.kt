package cz.cartkit.shared

import cz.cartkit.shared.model.Card
import cz.cartkit.shared.model.ListItem
import cz.cartkit.shared.model.ShoppingList
import cz.cartkit.shared.model.Store

enum class CardField { NAME, NUMBER, CUSTOMER_NUMBER, VALUE, NOTE, DATE }

/** Per-field limits also keep a complete SQLite row comfortably inside Android's CursorWindow. */
object FieldLimits {
    // M5 (09)
    const val WATCH_TERMS = 50
    const val TEMPLATES = 50
    const val MAX_BUDGET_MINOR = 9_999_999L
    const val NAME = 256
    const val CODE = 4096
    private const val NOTE_BYTES = 4096
    private const val ITEM_BYTES = 1024
    private const val TAG = 64
    private const val PATH = 256
    private const val DATE = 10

    private fun fits(value: String?, chars: Int) = value == null || value.length <= chars
    private fun fitsBytes(value: String?, bytes: Int) = value == null ||
        (value.length <= bytes && value.encodeToByteArray().size <= bytes)

    fun validCustomerNumber(value: String?) = value == null ||
        (value.trim().length <= 64 && value.none { it in "\n\r\u000B\u000C\u0085\u2028\u2029" })

    fun cardFields(number: String, value: String, note: String?, encoding: String?, date: String?) =
        oversizedCardField(number, value, note, encoding, date) == null

    fun oversizedCardField(number: String, value: String, note: String?, encoding: String?, date: String?): CardField? = when {
        !fits(number, CODE) -> CardField.NUMBER
        !fits(value, CODE) || !fits(encoding, TAG) -> CardField.VALUE
        !fitsBytes(note, NOTE_BYTES) -> CardField.NOTE
        !fits(date, DATE) -> CardField.DATE
        else -> null
    }

    // Stored values are already normalized by saveCard. A blank or untrimmed value from an imported
    // backup would be exported as a key that 1.0.1 cannot read, so it is rejected here.
    fun accepts(row: Card) = validCustomerNumber(row.customerNumber) && fits(row.customerNumber, 64) &&
        row.customerNumber.let { it == null || (it.isNotEmpty() && it == it.trim()) } &&
        cardFields(row.number, row.barcodeValue, row.note, row.barcodeEncoding, row.validUntil) &&
        fits(row.barcodeFormat, TAG) && fits(row.tileStyle, TAG) && fits(row.frontPhotoPath, PATH) &&
        fits(row.backPhotoPath, PATH) && fits(row.customImagePath, PATH)

    fun accepts(row: Store) = fits(row.name, NAME) && fits(row.chainId, TAG)
    // M7 (11)
    fun validCoordinates(row: Store): Boolean {
        val lat = row.latitude
        val lon = row.longitude
        if (lat == null || lon == null) return lat == null && lon == null
        return lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0
    }
    fun accepts(row: ShoppingList) = (!row.template || row.archived) &&
        (row.budgetMinor == null || row.budgetMinor in 1..MAX_BUDGET_MINOR) && fits(row.name, NAME) && fits(row.date, DATE) &&
        (row.branchId == null || (row.kind == ListKind.STORE && cz.cartkit.shared.flyer.storeId.matches(row.branchId)))
    fun itemText(text: String) = fitsBytes(text, ITEM_BYTES)
    private val flyerChain = Regex("[a-z0-9-]{1,64}")
    private fun offerFields(row: ListItem) =
        (row.flyerChainId?.matches(flyerChain) != false) && fits(row.flyerBranchId, 64) &&
        (row.offerValidTo == null || cz.cartkit.shared.list.listDate(row.offerValidTo) != null) &&
        (row.offerPriceMinor == null || (row.offerPriceMinor in 0L..9_999_999L && (row.offerValidTo != null || row.source == ItemSource.MANUAL)))

    fun accepts(row: ListItem) = offerFields(row) && itemText(row.text) && fitsBytes(row.note, NOTE_BYTES) &&
        fits(row.quantity, TAG) && fits(row.unit, TAG) && fits(row.category, NAME) && fits(row.flyerId, NAME) &&
        fits(row.photoPath, PATH) && fits(row.thumbnailPath, PATH) && fits(row.photoSha256, TAG)
}
