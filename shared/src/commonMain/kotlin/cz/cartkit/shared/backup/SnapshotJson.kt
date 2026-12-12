package cz.cartkit.shared.backup

import cz.cartkit.shared.*
import cz.cartkit.shared.model.*
import kotlin.uuid.Uuid
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

private fun uuid(text: String): Uuid = Uuid.parse(text).also { require(it.toString() == text) }

@Serializable
internal data class StoreData(
    val id: String,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long?,
    val rev: Long,
    val name: String,
    val chainId: String?,
    val colorArgb: Long,
    val position: Long,
    val favorite: Boolean,
    val latitude: Double?,
    val longitude: Double?,
) {
    fun row() = Store(
        id = uuid(id),
        createdAt = createdAt,
        updatedAt = updatedAt,
        deletedAt = deletedAt,
        rev = rev,
        name = name,
        chainId = chainId,
        colorArgb = colorArgb,
        position = position,
        favorite = favorite,
        latitude = latitude,
        longitude = longitude,
    )
}

private fun Store.data() = StoreData(
    id = id.toString(),
    createdAt = createdAt,
    updatedAt = updatedAt,
    deletedAt = deletedAt,
    rev = rev,
    name = name,
    chainId = chainId,
    colorArgb = colorArgb,
    position = position,
    favorite = favorite,
    latitude = latitude,
    longitude = longitude,
)

@Serializable
internal data class CardData(
    val id: String,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long?,
    val rev: Long,
    val storeId: String,
    val number: String,
    val barcodeFormat: String,
    val barcodeValue: String,
    val note: String?,
    val frontPhotoPath: String?,
    val backPhotoPath: String?,
    val lastUsedAt: Long?,
    val validUntil: String?,
    val favorite: Boolean,
    val position: Long,
    val barcodeEncoding: String?,
    val tileStyle: String,
    val customImagePath: String?,
    val customerNumber: String? = null,
) {
    fun row() = Card(
        id = uuid(id),
        createdAt = createdAt,
        updatedAt = updatedAt,
        deletedAt = deletedAt,
        rev = rev,
        storeId = uuid(storeId),
        number = number,
        barcodeFormat = barcodeFormat,
        barcodeValue = barcodeValue,
        note = note,
        frontPhotoPath = frontPhotoPath,
        backPhotoPath = backPhotoPath,
        lastUsedAt = lastUsedAt,
        validUntil = validUntil,
        favorite = favorite,
        position = position,
        barcodeEncoding = barcodeEncoding,
        tileStyle = tileStyle,
        customImagePath = customImagePath,
        // A blank or padded value from a foreign backup is stored like saveCard would store it.
        customerNumber = customerNumber?.trim()?.takeIf { it.isNotEmpty() },
    )
}

private fun Card.data() = CardData(
    id = id.toString(),
    createdAt = createdAt,
    updatedAt = updatedAt,
    deletedAt = deletedAt,
    rev = rev,
    storeId = storeId.toString(),
    number = number,
    barcodeFormat = barcodeFormat,
    barcodeValue = barcodeValue,
    note = note,
    frontPhotoPath = frontPhotoPath,
    backPhotoPath = backPhotoPath,
    lastUsedAt = lastUsedAt,
    validUntil = validUntil,
    favorite = favorite,
    position = position,
    barcodeEncoding = barcodeEncoding,
    tileStyle = tileStyle,
    customImagePath = customImagePath,
    customerNumber = customerNumber,
)

@Serializable
internal data class ShoppingListData(
    val id: String,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long?,
    val rev: Long,
    val name: String,
    val kind: String,
    val storeId: String?,
    val date: String?,
    val archived: Boolean,
    val branchId: String? = null,
    val template: Boolean = false,
    val budgetMinor: Long? = null,
) {
    fun row() = ShoppingList(
        id = uuid(id),
        createdAt = createdAt,
        updatedAt = updatedAt,
        deletedAt = deletedAt,
        rev = rev,
        name = name,
        kind = ListKind.valueOf(kind),
        storeId = storeId?.let(::uuid),
        date = date,
        template = template,
        budgetMinor = budgetMinor,
        archived = archived,
        branchId = branchId,
    )
}

private fun ShoppingList.data() = ShoppingListData(
    id = id.toString(),
    createdAt = createdAt,
    updatedAt = updatedAt,
    deletedAt = deletedAt,
    rev = rev,
    name = name,
    kind = kind.name,
    storeId = storeId?.toString(),
    date = date,
    template = template,
    budgetMinor = budgetMinor,
    archived = archived,
    branchId = branchId,
)

@Serializable
internal data class ListItemData(
    val id: String,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long?,
    val rev: Long,
    val listId: String,
    val text: String,
    val quantity: String?,
    val unit: String?,
    val category: String?,
    val note: String?,
    val checked: Boolean,
    val position: Long,
    val source: String,
    val flyerId: String?,
    val flyerPage: Long?,
    val cropLeft: Double?,
    val cropTop: Double?,
    val cropRight: Double?,
    val cropBottom: Double?,
    val photoPath: String?,
    val thumbnailPath: String?,
    val photoSha256: String?,
    val photoSource: String?,
    val flyerChainId: String? = null,
    val flyerBranchId: String? = null,
    val offerPriceMinor: Long? = null,
    val offerValidTo: String? = null,
) {
    fun row() = ListItem(
        id = uuid(id),
        createdAt = createdAt,
        updatedAt = updatedAt,
        deletedAt = deletedAt,
        rev = rev,
        listId = uuid(listId),
        text = text,
        quantity = quantity,
        unit = unit,
        category = category,
        note = note,
        checked = checked,
        position = position,
        source = ItemSource.valueOf(source),
        flyerId = flyerId,
        flyerPage = flyerPage,
        cropLeft = cropLeft,
        cropTop = cropTop,
        cropRight = cropRight,
        cropBottom = cropBottom,
        photoPath = photoPath,
        thumbnailPath = thumbnailPath,
        photoSha256 = photoSha256,
        photoSource = photoSource?.let(PhotoSource::valueOf),
        flyerChainId = flyerChainId,
        flyerBranchId = flyerBranchId,
        offerPriceMinor = offerPriceMinor,
        offerValidTo = offerValidTo,
    )
}

private fun ListItem.data() = ListItemData(
    id = id.toString(),
    createdAt = createdAt,
    updatedAt = updatedAt,
    deletedAt = deletedAt,
    rev = rev,
    listId = listId.toString(),
    text = text,
    quantity = quantity,
    unit = unit,
    category = category,
    note = note,
    checked = checked,
    position = position,
    source = source.name,
    flyerId = flyerId,
    flyerPage = flyerPage,
    cropLeft = cropLeft,
    cropTop = cropTop,
    cropRight = cropRight,
    cropBottom = cropBottom,
    photoPath = photoPath,
    thumbnailPath = thumbnailPath,
    photoSha256 = photoSha256,
    photoSource = photoSource?.name,
    flyerChainId = flyerChainId,
    flyerBranchId = flyerBranchId,
    offerPriceMinor = offerPriceMinor,
    offerValidTo = offerValidTo,
)

@Serializable
internal data class BranchData(val id: String, val createdAt: Long, val updatedAt: Long, val deletedAt: Long?,
    val rev: Long, val chainId: String, val branchId: String, val branchName: String) {
    fun row() = ChainBranch(uuid(id), createdAt, updatedAt, deletedAt, rev, chainId, branchId, branchName)
}

private fun ChainBranch.data() = BranchData(id.toString(), createdAt, updatedAt, deletedAt, rev, chainId, branchId, branchName)

// M7 (11)
@Serializable
internal data class ReminderData(val id: String, val createdAt: Long, val updatedAt: Long, val deletedAt: Long?,
    val rev: Long, val storeId: String, val days: Long, val minuteOfDay: Long, val enabled: Boolean) {
    fun row() = Reminder(uuid(id), createdAt, updatedAt, deletedAt, rev, uuid(storeId), days, minuteOfDay, enabled)
}

private fun Reminder.data() = ReminderData(id.toString(), createdAt, updatedAt, deletedAt, rev, storeId.toString(),
    days, minuteOfDay, enabled)

// M5 (09)
@Serializable
internal data class WatchTermData(val id: String, val createdAt: Long, val updatedAt: Long, val deletedAt: Long?,
    val rev: Long, val text: String, val chains: String, val enabled: Boolean) {
    fun row() = WatchTerm(uuid(id), createdAt, updatedAt, deletedAt, rev, text, chains, enabled)
}

private fun WatchTerm.data() = WatchTermData(id.toString(), createdAt, updatedAt, deletedAt, rev, text, chains, enabled)

@Serializable
internal data class SnapshotData(val stores: List<StoreData>, val cards: List<CardData>,
    val lists: List<ShoppingListData>, val items: List<ListItemData>, val chainBranches: List<BranchData> = emptyList(),
    val reminders: List<ReminderData> = emptyList(),
    val watchTerms: List<WatchTermData> = emptyList()) // M5 (09)

internal fun DataSnapshot.encode(): String = Json.encodeToString(SnapshotData(stores.map { it.data() },
    cards.map { it.data() }, lists.map { it.data() }, items.map { it.data() }, chainBranches.map { it.data() },
    reminders.map { it.data() }, watchTerms.map { it.data() }))

/** Same v1 document as encode(), without building a potentially oversized string before the byte check. */
internal fun DataSnapshot.writeJson(write: (String) -> Unit) {
    fun <T> section(name: String, rows: List<T>, encodeRow: (T) -> String) {
        write("\"" + name + "\":[")
        for ((index, row) in rows.withIndex()) {
            if (index != 0) write(",")
            write(encodeRow(row))
        }
        write("]")
    }
    write("{")
    section("stores", stores) { Json.encodeToString(it.data()) }
    write(",")
    section("cards", cards) { Json.encodeToString(it.data()) }
    write(",")
    section("lists", lists) { Json.encodeToString(it.data()) }
    write(",")
    section("items", items) { Json.encodeToString(it.data()) }
    if (chainBranches.isNotEmpty()) {
        write(",")
        section("chainBranches", chainBranches) { Json.encodeToString(it.data()) }
    }
    // M7 (11)
    if (reminders.isNotEmpty()) {
        write(",")
        section("reminders", reminders) { Json.encodeToString(it.data()) }
    }
    // M5 (09)
    if (watchTerms.isNotEmpty()) {
        write(",")
        section("watchTerms", watchTerms) { Json.encodeToString(it.data()) }
    }
    write("}")
}

internal fun decodeSnapshot(json: String): DataSnapshot {
    val data = Json.decodeFromString<SnapshotData>(json)
    return DataSnapshot(data.stores.map { it.row() }, data.cards.map { it.row() },
        data.lists.map { it.row() }, data.items.map { it.row() }, data.chainBranches.map { it.row() },
        data.reminders.map { it.row() }, data.watchTerms.map { it.row() })
}
