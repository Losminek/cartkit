package cz.cartkit.shared

import app.cash.sqldelight.ColumnAdapter
import app.cash.sqldelight.db.SqlDriver
import cz.cartkit.shared.db.NakupyDatabase
import cz.cartkit.shared.backup.*
import cz.cartkit.shared.card.preferredStores
import cz.cartkit.shared.chain.Chain
import cz.cartkit.shared.chain.ChainCatalog
import cz.cartkit.shared.chain.DEFAULT_CUSTOM_STORE_COLOR
import cz.cartkit.shared.chain.exactChain
import cz.cartkit.shared.card.searchKey
import cz.cartkit.shared.list.*
import cz.cartkit.shared.model.ChainBranch
import cz.cartkit.shared.model.Card
import cz.cartkit.shared.model.ListItem
import cz.cartkit.shared.model.ShoppingList
import cz.cartkit.shared.model.Store
// M7 (11)
import cz.cartkit.shared.model.Reminder
import cz.cartkit.shared.reminder.ReminderRules
import cz.cartkit.shared.reminder.ReminderTargets
// M5 (09)
import cz.cartkit.shared.model.WatchHit
import cz.cartkit.shared.model.WatchTerm
import cz.cartkit.shared.model.WatchTermState
import cz.cartkit.shared.watch.DELETED_WATCH_TEXT
import cz.cartkit.shared.watch.WatchRepository
import kotlin.time.Clock
import kotlin.uuid.Uuid

enum class ListKind { STORE, DAY, FREE }
enum class ItemSource { MANUAL, FLYER_CROP, FLYER_ITEM, WATCHLIST }
enum class PhotoSource { FLYER, CAMERA, GALLERY }

class CardDeletion internal constructor(
    val card: Card, val store: Store, internal val tombstone: Card, internal val storeAfter: Store,
    internal val openings: Long?,
)

/** The undo token of a deleted list or template. Its tombstone has already lost the name, store and budget. */
class ListDeletion internal constructor(val list: ShoppingList, internal val tombstone: ShoppingList, internal val items: List<ListItem>)
class ReminderDeletion internal constructor(val reminder: Reminder, internal val tombstone: Reminder)

/** Anything but a restored result has changed nothing. */
enum class DeletionUndo { RESTORED, RESTORED_WITHOUT_PHOTO, CHANGED, STORE_GONE, TEMPLATE_LIMIT, TERM_LIMIT, TERM_EXISTS }

data class CatalogCandidate(val store: Store, val chain: Chain)
enum class CatalogLinkResult { LINKED, ALREADY_LINKED, CHAIN_TAKEN, STORE_GONE, VERSION_LIMIT }
class CatalogLinkFailure(val result: CatalogLinkResult) : IllegalStateException()

class StaleCardDraft : IllegalStateException()

private object UuidAdapter : ColumnAdapter<Uuid, String> {
    override fun decode(databaseValue: String) = Uuid.parse(databaseValue)
    override fun encode(value: Uuid) = value.toString()
}

private inline fun <reified E : Enum<E>> enumAdapter() = object : ColumnAdapter<E, String> {
    override fun decode(databaseValue: String): E = enumValueOf<E>(databaseValue)
    override fun encode(value: E) = value.name
}

// Each edit reads the current row and writes its successor in the same SQLite transaction.
// The generated row classes contain the typed domain fields as well as the sync metadata.
class ShoppingRepository internal constructor(private val driver: SqlDriver, private val clock: Clock) {
    fun close() = driver.close()
    internal fun <T : Any> listTransaction(block: () -> T): T = database.transactionWithResult { block() }

    private val database = NakupyDatabase(
        driver,
        chainBranchAdapter = ChainBranch.Adapter(idAdapter = UuidAdapter),
        storeAdapter = Store.Adapter(idAdapter = UuidAdapter),
        cardAdapter = Card.Adapter(idAdapter = UuidAdapter, storeIdAdapter = UuidAdapter),
        shoppingListAdapter = ShoppingList.Adapter(
            idAdapter = UuidAdapter, storeIdAdapter = UuidAdapter, kindAdapter = enumAdapter<ListKind>(),
        ),
        listItemAdapter = ListItem.Adapter(
            idAdapter = UuidAdapter, listIdAdapter = UuidAdapter, sourceAdapter = enumAdapter<ItemSource>(),
            photoSourceAdapter = enumAdapter<PhotoSource>(),
        ),
        // M7 (11)
        reminderAdapter = Reminder.Adapter(idAdapter = UuidAdapter, storeIdAdapter = UuidAdapter),
        // M5 (09)
        watchTermAdapter = WatchTerm.Adapter(idAdapter = UuidAdapter),
        watchTermStateAdapter = WatchTermState.Adapter(termIdAdapter = UuidAdapter),
        watchHitAdapter = WatchHit.Adapter(termIdAdapter = UuidAdapter),
    )
    val flyers = cz.cartkit.shared.flyer.FlyerCache(database, clock)
    // M5 (09)
    val watch = WatchRepository(database, flyers, clock)
    var onAisleTripFinished: (() -> Unit)? = null
    private val aisles = AisleLearning(database) { onAisleTripFinished?.invoke() }
    private val queries = database.shoppingQueries
    private fun now() = clock.now().toEpochMilliseconds()
    fun scrubTombstones(time: Long) = database.transaction {
        database.watchQueries.scrubTermText(DELETED_WATCH_TEXT)
        queries.scrubCard(null)
        queries.scrubStore(null)
        queries.scrubShoppingList(null)
        queries.clampFutureItemDeletions(time)
        if (time >= Long.MIN_VALUE + PHOTO_GRACE_MS) queries.scrubExpiredItems(time - PHOTO_GRACE_MS)
    }

    fun branch(chainId: String) = queries.activeBranch(chainId).executeAsOneOrNull()

    fun selectBranch(chainId: String, branchId: String, branchName: String): ChainBranch = database.transactionWithResult {
        require(cz.cartkit.shared.chain.ChainCatalog.entries.any { it.id == chainId })
        require(cz.cartkit.shared.flyer.storeId.matches(branchId) && cz.cartkit.shared.flyer.validStoreLabel(branchName))
        val current = branch(chainId)
        if (current == null) {
            val time = now()
            queries.insertBranch(ChainBranch(Uuid.random(), time, time, null, 1, chainId, branchId, branchName))
        } else if (current.branchId != branchId || current.branchName != branchName) {
            check(queries.updateBranch(branchId, branchName, nextTime(current.updatedAt, current.rev), current.id, current.rev).value == 1L)
        }
        queries.activeBranch(chainId).executeAsOne()
    }

    fun clearBranch(chainId: String) = database.transaction {
        val current = branch(chainId) ?: return@transaction
        check(queries.deleteBranch(nextTime(current.updatedAt, current.rev), current.id, current.rev).value == 1L)
    }

    fun snapshot(): DataSnapshot = database.transactionWithResult {
        // Anchor legacy deletions on disk so later exports see the same start of retention.
        queries.clampFutureItemDeletions(now())
        // M7 (11)
        DataSnapshot(stores(true), cards(true), shoppingLists(true), listItems(true), queries.allBranches().executeAsList(),
            reminders(includeDeleted = true), watch.terms(includeDeleted = true)) // M5 (09)
    }

    fun preview(incoming: DataSnapshot, replace: Boolean) = planRestore(snapshot(), incoming, replace, now())

    /** Recheck the exact preview under the database lock before switching rows and files. */
    fun generationIsCommitted(token: String) = queries.committedGeneration(token).executeAsOne() == 1L
    fun restore(plan: RestorePlan, generation: String, replace: Boolean = false, switchFiles: () -> Unit) = database.transaction {
        if (snapshot() != plan.before) throw ImportFailure(ImportIssue.STALE)
        plan.after.validate(now())
        if (replace) {
            // M5 (09)
            watch.replace(plan.after.watchTerms)
            queries.clearBranches()
            plan.after.chainBranches.forEach(queries::insertBranch)
            queries.clearItems()
            queries.clearUsage()
            queries.clearCards()
            queries.clearLists()
            // M7 (11)
            reminderQueries.clearReminders()
            queries.clearStores()
            plan.after.stores.forEach(queries::insertStore)
            plan.after.reminders.forEach(reminderQueries::insertReminder)
            plan.after.cards.forEach(queries::insertCard)
            plan.after.lists.forEach(queries::insertShoppingList)
            plan.after.items.forEach(queries::insertListItem)
        } else mergeVersions(plan.before, plan.after)
        aisles.discardPending()
        val activeStores = plan.after.stores.filter { it.deletedAt == null }
        val retained = activeStores.mapTo(mutableSetOf()) { it.id }
        val chains = activeStores.mapNotNullTo(mutableSetOf()) { it.chainId }
        for (old in plan.before.stores) {
            if (old.deletedAt == null && old.id !in retained) aisles.reset(old, old.chainId !in chains)
        }
        queries.pruneUsage()
        scrubTombstones(now())
        queries.forgetGeneration()
        queries.commitGeneration(generation)
        switchFiles()
    }

    /** Imported revisions may resurrect tombstones. Reinsert only affected versions and their
     * dependants in FK order. Every removal is guarded, including rows already tombstoned. */
    private fun mergeVersions(before: DataSnapshot, after: DataSnapshot) {
        fun <T> changed(old: List<T>, new: List<T>, id: (T) -> Uuid): Set<Uuid> {
            val originals = old.associateBy(id)
            val versions = new.associateBy(id)
            require(versions.keys.containsAll(originals.keys))
            return versions.keys.filterTo(mutableSetOf()) { originals[it] != versions[it] }
        }
        // M5 (09)
        watch.merge(before.watchTerms, after.watchTerms, changed(before.watchTerms, after.watchTerms, WatchTerm::id))
        val branches = changed(before.chainBranches, after.chainBranches, ChainBranch::id)
        before.chainBranches.filter { it.id in branches }.forEach { check(queries.removeBranchVersion(it.id, it.rev).value == 1L) }
        after.chainBranches.filter { it.id in branches }.forEach(queries::insertBranch)
        val stores = changed(before.stores, after.stores, Store::id)
        // M7 (11)
        val reminders = changed(before.reminders, after.reminders, Reminder::id) +
            before.reminders.filter { it.storeId in stores }.map { it.id }
        before.reminders.filter { it.id in reminders }.forEach {
            check(reminderQueries.removeReminderVersion(it.id, it.rev).value == 1L)
        }
        val cards = changed(before.cards, after.cards, Card::id) +
            before.cards.filter { it.storeId in stores }.map { it.id }
        val lists = changed(before.lists, after.lists, ShoppingList::id) +
            before.lists.filter { it.storeId?.let(stores::contains) == true }.map { it.id }
        val items = changed(before.items, after.items, ListItem::id) +
            before.items.filter { it.listId in lists }.map { it.id }
        before.items.filter { it.id in items }.forEach { check(queries.removeItemVersion(it.id, it.rev).value == 1L) }
        before.cards.filter { it.id in cards }.forEach { check(queries.removeCardVersion(it.id, it.rev).value == 1L) }
        before.lists.filter { it.id in lists }.forEach { check(queries.removeListVersion(it.id, it.rev).value == 1L) }
        before.stores.filter { it.id in stores }.forEach { check(queries.removeStoreVersion(it.id, it.rev).value == 1L) }
        after.stores.filter { it.id in stores }.forEach(queries::insertStore)
        // M7 (11)
        after.reminders.filter { it.id in reminders }.forEach(reminderQueries::insertReminder)
        after.cards.filter { it.id in cards }.forEach(queries::insertCard)
        after.lists.filter { it.id in lists }.forEach(queries::insertShoppingList)
        after.items.filter { it.id in items }.forEach(queries::insertListItem)
    }
    private fun nextTime(previous: Long, rev: Long) = successorTime(previous, rev, now())

    fun createStore(name: String, colorArgb: Long): Store =
        database.transactionWithResult {
            val time = now()
            val row = Store(
                id = Uuid.random(),
                createdAt = time,
                updatedAt = time,
                deletedAt = null,
                rev = 1,
                name = name,
                chainId = null,
                colorArgb = colorArgb,
                position = 0,
                favorite = false,
                latitude = null,
                longitude = null,
            )
            require(FieldLimits.accepts(row))
            queries.insertStore(row)
            row
        }

    /** Picker projection. Existing foreign keys keep their original store. */
    fun selectableStores(active: List<Store> = stores()): List<Store> {
        val withCard = queries.activeCardStoreIds().executeAsList().toSet()
        return preferredStores(active, withCard)
            .distinctBy { it.chainId to (it.chainId ?: searchKey(it.name.trim())) }
            .sortedBy { searchKey(it.name) }
    }

    fun stores(includeDeleted: Boolean = false): List<Store> =
        (if (includeDeleted) queries.allStores() else queries.activeStores()).executeAsList()

    fun catalogCandidates(): List<CatalogCandidate> = database.transactionWithResult {
        val active = stores()
        val claimed = active.mapNotNullTo(mutableSetOf()) { it.chainId }
        val withCard = queries.activeCardStoreIds().executeAsList().toSet()
        active.mapNotNull { store ->
            if (store.chainId != null || store.id !in withCard) return@mapNotNull null
            val chain = exactChain(store.name) ?: return@mapNotNull null
            if (chain.id in claimed) null else CatalogCandidate(store, chain)
        }
    }

    fun linkStoreToChain(storeId: Uuid, chainId: String): CatalogLinkResult = database.transactionWithResult {
        val store = queries.readStore(storeId).executeAsOneOrNull()
        if (store == null || store.deletedAt != null) CatalogLinkResult.STORE_GONE
        else linkStoreToChain(store, chainId, store.name, store.colorArgb)
    }

    /** Caller owns the transaction. An edit from the form consumes a single store revision. */
    private fun linkStoreToChain(store: Store, chainId: String, name: String, color: Long): CatalogLinkResult {
        if (store.chainId != null) return CatalogLinkResult.ALREADY_LINKED
        val chain = ChainCatalog.entries.first { it.id == chainId }
        if (stores().any { it.chainId == chainId }) return CatalogLinkResult.CHAIN_TAKEN
        if (!canAdvanceVersion(store.updatedAt, store.rev, now())) return CatalogLinkResult.VERSION_LIMIT
        editStore(store.id) {
            it.copy(name = name, chainId = chain.id, colorArgb = if (color == DEFAULT_CUSTOM_STORE_COLOR) chain.color else color)
        }
        return CatalogLinkResult.LINKED
    }

    /** [change] must be a pure function and must not call the repository. */
    fun editStore(id: Uuid, change: (Store) -> Store): Store =
        database.transactionWithResult {
            val current = requireNotNull(queries.readStore(id).executeAsOneOrNull())
            require(current.deletedAt == null)
            val edited = change(current)
            require(FieldLimits.accepts(edited) && edited.position in -MAX_POSITION..MAX_POSITION)
            // M7 (11)
            require(FieldLimits.validCoordinates(edited))
            val affectedRows = queries.updateStore(
                name = edited.name,
                chainId = edited.chainId,
                colorArgb = edited.colorArgb,
                position = edited.position,
                favorite = edited.favorite,
                latitude = edited.latitude,
                longitude = edited.longitude,
                updatedAt = nextTime(current.updatedAt, current.rev),
                id = id,
                rev = current.rev,
            ).value
            check(affectedRows == 1L) { "Store $id changed during edit" }
            queries.readStore(id).executeAsOne()
        }

    private fun storeInUse(id: Uuid) =
        queries.activeCardsForStore(id).executeAsOne() != 0L ||
            queries.activeListsForStore(id).executeAsOne() != 0L ||
            reminderQueries.activeRemindersForStore(id).executeAsOne() != 0L

    fun deleteStore(id: Uuid) {
        database.transaction {
            val row = queries.readStore(id).executeAsOneOrNull() ?: return@transaction
            if (row.deletedAt != null) return@transaction
            require(!storeInUse(id)) { "Store is in use" }
            val time = nextTime(row.updatedAt, row.rev)
            queries.deleteStore(stamp = time, id = id)
            queries.scrubStore(id)
            aisles.reset(row, row.chainId != null && stores().none { it.chainId == row.chainId })
        }
    }

    fun createCard(storeId: Uuid, number: String, barcodeFormat: String, barcodeValue: String): Card =
        database.transactionWithResult {
            val row = newCard(Uuid.random(), storeId, number, barcodeFormat, barcodeValue, 0)
            require(FieldLimits.accepts(row))
            requireActiveStore(row.storeId)
            queries.insertCard(row)
            row
        }

    private fun newCard(id: Uuid, storeId: Uuid, number: String, barcodeFormat: String,
                        barcodeValue: String, position: Long): Card {
        val time = now()
        return Card(
            id = id,
            createdAt = time,
            updatedAt = time,
            deletedAt = null,
            rev = 1,
            storeId = storeId,
            number = number,
            barcodeFormat = barcodeFormat,
            barcodeValue = barcodeValue,
            note = null,
            frontPhotoPath = null,
            backPhotoPath = null,
            lastUsedAt = null,
            validUntil = null,
            favorite = false,
            position = position,
            barcodeEncoding = null,
            tileStyle = "AUTO",
            customImagePath = null,
            customerNumber = null,
        )
    }

    fun cards(includeDeleted: Boolean = false): List<Card> =
        (if (includeDeleted) queries.allCards() else queries.activeCards()).executeAsList()

    /** [change] must be a pure function and must not call the repository. */
    fun editCard(id: Uuid, change: (Card) -> Card): Card = editCard(id, null, change)

    private fun editCard(id: Uuid, original: Card?, change: (Card) -> Card): Card =
        database.transactionWithResult {
            val current = queries.readCard(id).executeAsOneOrNull()
            if (original != null && current != original) throw StaleCardDraft()
            requireNotNull(current)
            require(current.deletedAt == null)
            val edited = change(current)
            require(FieldLimits.accepts(edited) && edited.position in -MAX_POSITION..MAX_POSITION)
            requireActiveStore(edited.storeId)
            val affectedRows = queries.updateCard(
                storeId = edited.storeId,
                number = edited.number,
                customerNumber = edited.customerNumber,
                barcodeFormat = edited.barcodeFormat,
                barcodeValue = edited.barcodeValue,
                note = edited.note,
                frontPhotoPath = edited.frontPhotoPath,
                backPhotoPath = edited.backPhotoPath,
                lastUsedAt = edited.lastUsedAt,
                validUntil = edited.validUntil,
                favorite = edited.favorite,
                position = edited.position,
                barcodeEncoding = edited.barcodeEncoding,
                tileStyle = edited.tileStyle,
                customImagePath = edited.customImagePath,
                updatedAt = nextTime(current.updatedAt, current.rev),
                id = id,
                rev = current.rev,
            ).value
            check(affectedRows == 1L) { "Card $id changed during edit" }
            queries.readCard(id).executeAsOne()
        }

    fun usageCounts() = queries.allCardUsage().executeAsList().associate { it.cardKey to it.openings }

    fun markCardUsed(id: Uuid): Card = database.transactionWithResult {
        val used = now()
        val card = queries.readCard(id).executeAsOne()
        require(card.deletedAt == null)
        check(queries.recordCardUse(used, id, card.rev).value == 1L)
        queries.countOpening(id.toString())
        card.copy(lastUsedAt = used)
    }

    fun toggleFavorite(id: Uuid) = editCard(id) { it.copy(favorite = !it.favorite) }

    fun moveCard(id: Uuid, offset: Int) = database.transaction {
        val ordered = cards().sortedWith(compareBy<Card>({ it.position }, { it.id })).toMutableList()
        val from = ordered.indexOfFirst { it.id == id }
        require(from >= 0)
        val to = (from + offset).coerceIn(ordered.indices)
        ordered.add(to, ordered.removeAt(from))
        ordered.forEachIndexed { index, card ->
            if (card.position != index.toLong()) editCard(card.id) { it.copy(position = index.toLong()) }
        }
    }

    /** Store creation, color change and the complete card edit share one transaction. */
    fun saveCard(
        id: Uuid, original: Card?, storeId: Uuid?, chainId: String?, storeName: String,
        color: Long, number: String, format: String, value: String, originalStore: Store?,
        customerNumber: String? = original?.customerNumber, change: (Card) -> Card,
    ): Card = database.transactionWithResult {
        fun applyDraft(base: Card): Card {
            val edited = change(base.copy(customerNumber = customerNumber))
            val customer = edited.customerNumber
            require(FieldLimits.validCustomerNumber(customer))
            return edited.copy(customerNumber = customer?.trim()?.ifEmpty { null })
        }
        val store = resolveStore(storeId, chainId, storeName, color)
        if (original != null && originalStore != null && originalStore.chainId == null && chainId != null) {
            if (store.chainId != null) throw CatalogLinkFailure(CatalogLinkResult.ALREADY_LINKED)
            if (store != originalStore || store.id != original.storeId) throw StaleCardDraft()
            if (!canAdvanceVersion(original.updatedAt, original.rev, now())) throw CatalogLinkFailure(CatalogLinkResult.VERSION_LIMIT)
            val result = linkStoreToChain(store, chainId, storeName, color)
            if (result != CatalogLinkResult.LINKED) throw CatalogLinkFailure(result)
        } else if (storeId != null && (store.colorArgb != color || store.name != storeName)) {
            if (store != originalStore) throw StaleCardDraft()
            if (original != null || canAdvanceVersion(store.updatedAt, store.rev, now())) {
                editStore(store.id) { it.copy(name = storeName, colorArgb = color) }
            }
        }
        if (original == null) {
            val existing = cards()
            val last = existing.maxOfOrNull { it.position } ?: -1
            val position = if (last < MAX_POSITION) last + 1
            else if (existing.any { !canAdvanceVersion(it.updatedAt, it.rev, now()) })
                freePosition(existing.map { it.position }, 1)
            else {
                existing.sortedWith(compareBy(Card::position, Card::id)).forEachIndexed { index, card ->
                    if (card.position != index.toLong()) editCard(card.id) { it.copy(position = index.toLong()) }
                }
                existing.size.toLong()
            }
            val new = newCard(id, store.id, number, format, value, position)
            val row = applyDraft(new).copy(id = id, storeId = store.id, rev = 1, createdAt = new.createdAt,
                updatedAt = new.updatedAt, deletedAt = null)
            require(FieldLimits.accepts(row) && row.position in -MAX_POSITION..MAX_POSITION)
            queries.insertCard(row)
            row
        } else {
            editCard(id, original) {
                applyDraft(it).copy(storeId = store.id, number = number, barcodeFormat = format, barcodeValue = value)
            }
        }
    }

    private fun resolveStore(storeId: Uuid?, chainId: String?, name: String, color: Long): Store {
        if (storeId != null) return queries.readStore(storeId).executeAsOneOrNull()?.takeIf { it.deletedAt == null }
            ?: throw StaleCardDraft()
        chainId?.let { chain -> stores().firstOrNull { it.chainId == chain }?.let { return it } }
        if (chainId == null) {
            val key = searchKey(name.trim())
            val withCard = queries.activeCardStoreIds().executeAsList().toSet()
            val reusable = stores().firstOrNull {
                it.chainId == null && it.id !in withCard && searchKey(it.name.trim()) == key
            }
            if (reusable != null) {
                if (reusable.colorArgb != color && canAdvanceVersion(reusable.updatedAt, reusable.rev, now())) {
                    return editStore(reusable.id) { it.copy(colorArgb = color) }
                }
                return reusable
            }
        }
        val store = createStore(name, color)
        return if (chainId == null) store else editStore(store.id) { it.copy(chainId = chainId) }
    }

    fun createStoreList(name: String, storeId: Uuid?, chainId: String?, storeName: String, color: Long) =
        database.transactionWithResult {
            val store = resolveStore(storeId, chainId, storeName, color)
            createShoppingList(name, ListKind.STORE, storeId = store.id)
        }

    fun deleteCard(id: Uuid) {
        database.transaction {
            val row = queries.readCard(id).executeAsOneOrNull() ?: return@transaction
            if (row.deletedAt != null) return@transaction
            val time = nextTime(row.updatedAt, row.rev)
            queries.forgetCardUsage(id.toString())
            queries.deleteCard(stamp = time, id = id)
            queries.scrubCard(id)
            val store = queries.readStore(row.storeId).executeAsOne()
            // A later merge may need a successor to restore a referenced store.
            if (store.chainId == null && store.rev < MAX_REV - 1 &&
                canAdvanceVersion(store.updatedAt, store.rev, now()) && !storeInUse(store.id)) {
                deleteStore(store.id)
            }
        }
    }

    /** Returns an undo token only when both tombstones can have a successor. */
    fun deleteCardForUndo(id: Uuid): CardDeletion? = database.transactionWithResult {
        val card = queries.readCard(id).executeAsOne()
        check(card.deletedAt == null)
        val store = queries.readStore(card.storeId).executeAsOne()
        val openings = queries.usageForCard(id.toString()).executeAsOneOrNull()
        deleteCard(id)
        val tombstone = queries.readCard(id).executeAsOne()
        val storeAfter = queries.readStore(store.id).executeAsOne()
        val time = now()
        if (!canAdvanceVersion(tombstone.updatedAt, tombstone.rev, time) ||
            (storeAfter.deletedAt != null && !canAdvanceVersion(storeAfter.updatedAt, storeAfter.rev, time))) {
            return@transactionWithResult null
        }
        CardDeletion(card, store, tombstone, storeAfter, openings)
    }

    fun undoCardDeletion(deletion: CardDeletion) = database.transaction {
        val card = deletion.card
        val store = deletion.store
        val tombstone = deletion.tombstone
        val storeAfter = deletion.storeAfter
        if (queries.readCard(card.id).executeAsOneOrNull() != tombstone) throw StaleCardDraft()
        if (storeAfter.deletedAt != null) {
            if (queries.readStore(store.id).executeAsOneOrNull() != storeAfter) throw StaleCardDraft()
            check(queries.restoreDeletedStore(
                createdAt = store.createdAt, stamp = nextTime(storeAfter.updatedAt, storeAfter.rev),
                name = store.name, chainId = store.chainId, colorArgb = store.colorArgb, position = store.position,
                favorite = store.favorite, latitude = store.latitude, longitude = store.longitude,
                id = store.id, rev = storeAfter.rev,
            ).value == 1L)
        } else requireActiveStore(store.id)
        check(queries.removeCardVersion(card.id, tombstone.rev).value == 1L)
        queries.insertCard(card.copy(rev = tombstone.rev + 1, updatedAt = nextTime(tombstone.updatedAt, tombstone.rev)))
        deletion.openings?.let { queries.restoreCardUsage(card.id.toString(), it) }
    }

    private fun selectedBranchForStore(store: Uuid?) = store?.let { queries.readStore(it).executeAsOneOrNull() }
        ?.chainId?.let(::branch)?.branchId

    fun createShoppingList(name: String, kind: ListKind = ListKind.FREE, storeId: Uuid? = null, date: String? = null,
                           budgetMinor: Long? = null): ShoppingList =
        database.transactionWithResult {
            val time = now()
            val row = ShoppingList(
                id = Uuid.random(),
                createdAt = time,
                updatedAt = time,
                deletedAt = null,
                rev = 1,
                name = name,
                kind = kind,
                storeId = storeId,
                date = date,
                archived = false,
                template = false,
                budgetMinor = budgetMinor,
                branchId = selectedBranchForStore(storeId),
            )
            validateList(row)
            queries.insertShoppingList(row)
            row
        }

    fun shoppingLists(includeDeleted: Boolean = false): List<ShoppingList> =
        (if (includeDeleted) queries.allShoppingLists() else queries.activeShoppingLists()).executeAsList()

    /** [change] must be a pure function and must not call the repository. */
    fun editShoppingList(id: Uuid, original: ShoppingList? = null, change: (ShoppingList) -> ShoppingList): ShoppingList =
        database.transactionWithResult {
            val current = queries.readShoppingList(id).executeAsOneOrNull()
            if (original != null && current != original) throw StaleListDraft()
            requireNotNull(current)
            require(current.deletedAt == null)
            val changed = change(current)
            val edited = if (changed.storeId == current.storeId) changed
                else changed.copy(branchId = selectedBranchForStore(changed.storeId))
            require(edited.template == current.template)
            if (current.template) require(edited == current.copy(name = edited.name))
            else if (current.archived) require(edited == current.copy(archived = false))
            validateList(edited)
            if (current.storeId != edited.storeId || current.branchId != edited.branchId) {
                aisles.finishBeforeReassignment(id.toString())
            } else if (!current.archived && edited.archived) {
                aisles.finishIfLastList(id.toString())
            }
            val affectedRows = queries.updateShoppingList(
                name = edited.name,
                kind = edited.kind,
                storeId = edited.storeId,
                date = edited.date,
                archived = edited.archived,
                budgetMinor = edited.budgetMinor,
                branchId = edited.branchId,
                updatedAt = nextTime(current.updatedAt, current.rev),
                id = id,
                rev = current.rev,
            ).value
            check(affectedRows == 1L) { "ShoppingList $id changed during edit" }
            queries.readShoppingList(id).executeAsOne()
        }

    fun deleteShoppingList(id: Uuid) {
        database.transaction {
            val row = queries.readShoppingList(id).executeAsOneOrNull() ?: return@transaction
            if (row.deletedAt != null) return@transaction
            val deletedAt = now()
            val time = successorTime(row.updatedAt, row.rev, deletedAt)
            verify(queries.unsafeItemSuccessor(id, MAX_REV, latestSyncTime(deletedAt)).executeAsOne() == 0L, ImportIssue.SYNC_RANGE)
            aisles.finishIfLastList(id.toString())
            queries.deleteListContents(deletedAt = deletedAt, stamp = time, listId = id)
            queries.deleteShoppingList(stamp = time, id = id)
            queries.scrubShoppingList(id)
        }
    }

    /** Deletes the list. Null means that it or one of its items can no longer have the successor that undo needs. */
    fun deleteShoppingListForUndo(id: Uuid): ListDeletion? = database.transactionWithResult {
        val list = queries.readShoppingList(id).executeAsOne()
        check(list.deletedAt == null)
        val items = itemsForList(id).map { it.id }
        deleteShoppingList(id)
        val tombstone = queries.readShoppingList(id).executeAsOne()
        val deleted = items.map { queries.readListItem(it).executeAsOne() }
        val time = now()
        if (!canAdvanceVersion(tombstone.updatedAt, tombstone.rev, time) ||
            deleted.any { !canAdvanceVersion(it.updatedAt, it.rev, time) }) return@transactionWithResult null
        ListDeletion(list, tombstone, deleted)
    }

    /** Restores the list with exactly the items deleted together with it, or nothing at all. */
    fun undoListDeletion(deletion: ListDeletion, photoExists: (ListItem) -> Boolean): DeletionUndo =
        database.transactionWithResult {
            val list = deletion.list
            val tombstone = deletion.tombstone
            if (queries.readShoppingList(list.id).executeAsOneOrNull() != tombstone) return@transactionWithResult DeletionUndo.CHANGED
            val rows = deletion.items.map { item ->
                queries.readListItem(item.id).executeAsOneOrNull()?.takeIf { it.isSameDeletion(item) }
                    ?: return@transactionWithResult DeletionUndo.CHANGED
            }
            if (list.storeId != null && !activeStore(list.storeId)) return@transactionWithResult DeletionUndo.STORE_GONE
            if (list.template && templates().size >= FieldLimits.TEMPLATES) return@transactionWithResult DeletionUndo.TEMPLATE_LIMIT
            check(queries.restoreDeletedList(createdAt = list.createdAt, stamp = nextTime(tombstone.updatedAt, tombstone.rev),
                name = list.name, kind = list.kind, storeId = list.storeId, date = list.date, archived = list.archived,
                branchId = list.branchId, template = list.template, budgetMinor = list.budgetMinor,
                id = list.id, rev = tombstone.rev).value == 1L)
            var missing = false
            for (row in rows) {
                val lost = row.photoPath != null && !photoExists(row)
                missing = missing || lost
                val restored = if (lost) row.withPhoto(null) else row
                check(queries.restoreItemWithList(stamp = nextTime(row.updatedAt, row.rev), photoPath = restored.photoPath,
                    thumbnailPath = restored.thumbnailPath, photoSha256 = restored.photoSha256, photoSource = restored.photoSource,
                    id = row.id, rev = row.rev, listId = list.id).value == 1L)
            }
            if (missing) DeletionUndo.RESTORED_WITHOUT_PHOTO else DeletionUndo.RESTORED
        }

    /** A snapshot can clamp deletedAt backwards without editing the deleted version. */
    private fun ListItem.isSameDeletion(tombstone: ListItem): Boolean {
        val at = deletedAt ?: return false
        val original = tombstone.deletedAt ?: return false
        return at <= original && text.isNotEmpty() && this == tombstone.copy(deletedAt = at)
    }

    fun setArchived(original: ShoppingList, archived: Boolean) =
        editShoppingList(original.id, original) { it.copy(archived = archived) }

    /** Returns false when the caller must ask what to do with remaining items. */
    fun archiveList(original: ShoppingList, choice: ArchiveChoice = ArchiveChoice.Ask): Boolean =
        database.transactionWithResult {
            requireCurrent(original)
            requireActiveList(original.id)
            if (choice == ArchiveChoice.Ask && remainingItemCount(original.id) > 0) return@transactionWithResult false
            val target = when (choice) {
                is ArchiveChoice.Move -> choice.id.also {
                    require(it != original.id)
                    requireActiveList(it)
                }
                is ArchiveChoice.Create -> {
                    require(choice.name.isNotBlank())
                    createShoppingList(choice.name.trim(), original.kind, original.storeId, original.date).id
                }
                ArchiveChoice.Ask, ArchiveChoice.Keep -> null
            }
            if (target != null) {
                val remaining = itemsForList(original.id).filterNot { it.checked }
                if (remaining.isNotEmpty()) {
                    val first = nextPosition(target, remaining.size)
                    for ((offset, item) in remaining.withIndex()) {
                        aisles.forgetItem(original.id, item.id)
                        val updated = queries.moveRemainingItem(target = target, position = first + offset,
                            stamp = nextTime(item.updatedAt, item.rev), id = item.id, source = original.id, rev = item.rev)
                        if (updated.value != 1L) throw StaleListDraft()
                    }
                }
            }
            setArchived(original, true)
            true
        }

    private fun freePosition(positions: List<Long>, count: Int): Long {
        var start = 0L
        for (used in positions.sorted()) {
            if (used < start) continue
            if (used - start >= count) break
            start = used + 1
        }
        return start
    }

    private fun nextPosition(listId: Uuid, count: Int = 1): Long {
        val last = queries.lastPosition(listId).executeAsOneOrNull() ?: return 0
        if (last <= MAX_POSITION - count) return last + 1
        val rows = itemsForList(listId).sortedWith(compareBy(ListItem::position, ListItem::id))
        if (rows.any { !canAdvanceVersion(it.updatedAt, it.rev, now()) })
            return freePosition(rows.map { it.position }, count)
        rows.forEachIndexed { index, row ->
            if (row.position != index.toLong()) {
                check(queries.repositionItem(index.toLong(), nextTime(row.updatedAt, row.rev), row.id, row.rev).value == 1L)
            }
        }
        return rows.size.toLong()
    }

    /** [configure] can publish files for the newly allocated UUID. It must not write database rows. */
    fun createListItem(listId: Uuid, text: String, source: ItemSource = ItemSource.MANUAL,
                       configure: (ListItem) -> ListItem = { it }): ListItem = database.transactionWithResult {
        requireActiveList(listId)
        insertListItem(listId, text, source, nextPosition(listId), configure)
    }

    fun addListItem(listId: Uuid, text: String, allowDuplicate: Boolean, source: ItemSource = ItemSource.MANUAL,
                    configure: (ListItem) -> ListItem = { it }): AddedItem = database.transactionWithResult {
        val list = requireNotNull(shoppingList(listId))
        require(!list.archived && list.deletedAt == null)
        val duplicate = itemNameKey(text) in remainingNameKeys(listId)
        if (duplicate && !allowDuplicate) throw DuplicateListItem()
        val item = insertListItem(listId, text, source, nextPosition(listId), configure)
        AddedItem(item, ItemAddition(list.id, list.name, duplicate))
    }

    private fun remainingNameKeys(listId: Uuid) =
        queries.remainingNames(listId).executeAsList().mapTo(mutableSetOf(), ::itemNameKey)

    private fun insertListItem(listId: Uuid, text: String, source: ItemSource, position: Long,
                               configure: (ListItem) -> ListItem): ListItem {
        val time = now()
        val row = ListItem(
            id = Uuid.random(),
            createdAt = time,
            updatedAt = time,
            deletedAt = null,
            rev = 1,
            listId = listId,
            text = text,
            quantity = null,
            unit = null,
            category = null,
            note = null,
            checked = false,
            position = position,
            source = source,
            flyerId = null,
            flyerPage = null,
            cropLeft = null,
            cropTop = null,
            cropRight = null,
            cropBottom = null,
            photoPath = null,
            thumbnailPath = null,
            photoSha256 = null,
            photoSource = null,
            flyerChainId = null,
            flyerBranchId = null,
            offerPriceMinor = null,
            offerValidTo = null,
        )
        val item = configure(row).copy(id = row.id, listId = listId, position = row.position,
            createdAt = time, updatedAt = time, rev = 1, deletedAt = null)
        validateItem(item)
        requireActiveList(listId)
        queries.insertListItem(item)
        return item
    }

    fun listItems(includeDeleted: Boolean = false): List<ListItem> =
        (if (includeDeleted) queries.allListItems() else queries.activeListItems()).executeAsList()

    fun listsWithBranchItems(chain: String, branch: String) =
        queries.listsWithBranchItems(chain, branch).executeAsList().toSet()

    fun itemsForList(id: Uuid) = queries.itemsForList(id).executeAsList()
    fun shoppingList(id: Uuid) = queries.readShoppingList(id).executeAsOneOrNull()
    fun listItem(id: Uuid) = queries.readListItem(id).executeAsOneOrNull()
    fun remainingItemCount(id: Uuid) = queries.remainingItemCount(id).executeAsOne()
    fun firstRemainingItems(id: Uuid, limit: Long) = queries.firstRemainingItems(id, limit).executeAsList()
    fun overview(today: String, stores: List<Store> = this.stores(), includeTemplates: Boolean = false): List<ListSummary> = database.transactionWithResult {
        aisles.finishExpired(now())
        val counts = queries.listItemCounts().executeAsList().associate { it.listId to ItemCounts(it.remaining.toInt(), it.total.toInt()) }
        listOverview(shoppingLists(), stores, counts, today, includeTemplates)
    }
    fun storePurchaseHistory(storeId: Uuid) = queries.storePurchaseHistory(storeId, HISTORY_LIMIT.toLong()).executeAsList()
    fun itemHistory() = queries.itemHistory(HISTORY_LIMIT.toLong()).executeAsList()

    /** [change] must be a pure function and must not call the repository. */
    fun editListItem(id: Uuid, original: ListItem? = null, change: (ListItem) -> ListItem): ListItem =
        database.transactionWithResult {
            val current = queries.readListItem(id).executeAsOneOrNull()
            if (original != null && current != original) throw StaleListDraft()
            requireNotNull(current)
            require(current.deletedAt == null)
            requireActiveList(current.listId)
            val edited = change(current)
            validateItem(edited)
            requireActiveList(edited.listId)
            if (current.listId != edited.listId) aisles.forgetItem(current.listId, current.id)
            val affectedRows = queries.updateListItem(
                listId = edited.listId,
                text = edited.text,
                quantity = edited.quantity,
                unit = edited.unit,
                category = edited.category,
                note = edited.note,
                checked = edited.checked,
                position = if (current.listId == edited.listId) current.position else nextPosition(edited.listId),
                source = edited.source,
                flyerId = edited.flyerId,
                flyerPage = edited.flyerPage,
                cropLeft = edited.cropLeft,
                cropTop = edited.cropTop,
                cropRight = edited.cropRight,
                cropBottom = edited.cropBottom,
                photoPath = edited.photoPath,
                thumbnailPath = edited.thumbnailPath,
                photoSha256 = edited.photoSha256,
                photoSource = edited.photoSource,
                flyerChainId = edited.flyerChainId,
                flyerBranchId = edited.flyerBranchId,
                offerPriceMinor = edited.offerPriceMinor,
                offerValidTo = edited.offerValidTo,
                updatedAt = nextTime(current.updatedAt, current.rev),
                id = id,
                rev = current.rev,
            ).value
            check(affectedRows == 1L) { "ListItem $id changed during edit" }
            queries.readListItem(id).executeAsOne()
        }

    fun moveItem(original: ListItem, target: Uuid) =
        editListItem(original.id, original) { it.copy(listId = target) }

    fun setItemChecked(listId: Uuid, id: Uuid, checked: Boolean): Boolean = database.transactionWithResult {
        val item = queries.readListItem(id).executeAsOneOrNull()
        if (item == null || item.listId != listId || item.deletedAt != null || item.checked == checked)
            return@transactionWithResult false
        val list = shoppingList(listId)
        if (list == null || list.archived || list.deletedAt != null) return@transactionWithResult false
        editListItem(id, item) { it.copy(checked = checked) }
        aisles.checked(list, item, checked, chainOf(list), now())
        true
    }

    fun deleteListItem(id: Uuid): ListItem? =
        database.transactionWithResult {
            val row = queries.readListItem(id).executeAsOneOrNull() ?: return@transactionWithResult null
            if (row.deletedAt != null) return@transactionWithResult null
            requireActiveList(row.listId)
            val deletedAt = now()
            val time = successorTime(row.updatedAt, row.rev, deletedAt)
            aisles.forgetItem(row.listId, id)
            check(queries.tombstoneItemVersion(deletedAt = deletedAt, stamp = time, id = id, rev = row.rev).value == 1L)
            queries.readListItem(id).executeAsOne()
        }

    private fun makeRoomForUndo(item: ListItem): Long {
        val active = itemsForList(item.listId).filter { it.checked == item.checked }
        val positions = active.mapTo(mutableSetOf()) { it.position }
        if (item.position !in positions) return item.position
        val time = now()
        fun shift(range: LongRange, offset: Long): Boolean {
            val rows = active.filter { it.position in range }
            if (rows.any { !canAdvanceVersion(it.updatedAt, it.rev, time) }) return false
            for (row in rows) {
                val stamp = successorTime(row.updatedAt, row.rev, time)
                check(queries.repositionItem(row.position + offset, stamp, row.id, row.rev).value == 1L)
            }
            return true
        }
        var right = item.position + 1
        while (right in positions) right++
        if (right <= MAX_POSITION && shift(item.position until right, 1)) {
            return item.position
        }
        var left = item.position - 1
        while (left in positions) left--
        if (left < -MAX_POSITION) return right
        if (shift((left + 1) until item.position, -1)) return item.position - 1
        // Both shifts are blocked. Restore into the free slot before the occupied group.
        return left
    }

    fun undoDelete(tombstone: ListItem, photoExists: (ListItem) -> Boolean): UndoResult = database.transactionWithResult {
        val row = queries.readListItem(tombstone.id).executeAsOneOrNull()
        if (row == null || !row.isSameDeletion(tombstone) || !writableList(row.listId))
            return@transactionWithResult UndoResult.UNAVAILABLE
        val missing = row.photoPath != null && !photoExists(row)
        val restored = if (missing) row.withPhoto(null) else row
        val count = queries.restoreItemVersion(position = makeRoomForUndo(row), id = row.id, rev = row.rev, stamp = nextTime(row.updatedAt, row.rev),
            photoPath = restored.photoPath, thumbnailPath = restored.thumbnailPath, photoSha256 = restored.photoSha256,
            photoSource = restored.photoSource).value
        when {
            count == 0L -> rollback(UndoResult.UNAVAILABLE)
            count != 1L -> error("Unexpected restore count")
            missing -> UndoResult.RESTORED_WITHOUT_PHOTO
            else -> UndoResult.RESTORED
        }
    }

    private fun chainOf(list: ShoppingList) = list.storeId?.let { queries.readStore(it).executeAsOne().chainId }

    fun aisleOrder(listId: Uuid): AisleOrder = aisleOrder(listId, null)

    /** A widget keeps its last displayed order while this store has an unfinished trip. */
    fun aisleOrder(listId: Uuid, pendingSnapshot: (() -> AisleOrder?)?): AisleOrder = database.transactionWithResult {
        aisles.finishExpired(now())
        val list = shoppingList(listId)
        val store = list?.storeId
        if (list == null || store == null || list.deletedAt != null || list.archived || list.template)
            return@transactionWithResult AisleOrder(0, emptyMap())
        if (pendingSnapshot != null && aisles.hasPending(store)) pendingSnapshot()?.let { return@transactionWithResult it }
        aisles.order(list, chainOf(list))
    }

    fun resetAisleOrder(storeId: Uuid) = database.transaction {
        val store = queries.readStore(storeId).executeAsOne()
        aisles.reset(store, includeBranches = true)
    }

    fun resetAllAisleOrders() = database.transaction { aisles.resetAll() }

    private fun requireCurrent(list: ShoppingList) {
        if (shoppingList(list.id) != list) throw StaleListDraft()
        require(list.deletedAt == null)
    }

    fun reuseList(original: ShoppingList, name: String, date: String?,
                  copyPhoto: (ListItem, Uuid) -> ItemPhoto?): ShoppingList = database.transactionWithResult {
        requireCurrent(original)
        require(original.archived && !original.template)
        reuseList(original, name, date, null, copyPhoto).list
    }

    fun templates() = queries.templates().executeAsList()

    /** Copy files under their new item IDs. Replacement and both tombstones commit with the copy. */
    fun saveAsTemplate(original: ShoppingList, name: String, replace: ShoppingList? = null,
                       copyPhoto: (ListItem, Uuid) -> ItemPhoto?): ShoppingList = database.transactionWithResult {
        requireCurrent(original)
        require(!original.template)
        if (replace == null) require(templates().size < FieldLimits.TEMPLATES)
        else {
            requireCurrent(replace)
            require(replace.template)
        }
        val target = reuseList(original, name, original.date, null, copyPhoto).list
        // The intermediate writable list is never visible outside this transaction.
        queries.markNewTemplate(branchId = original.branchId, id = target.id)
        if (replace != null) deleteShoppingList(replace.id)
        queries.readShoppingList(target.id).executeAsOne()
    }

    fun createFromTemplate(original: ShoppingList, copyPhoto: (ListItem, Uuid) -> ItemPhoto?): TemplateResult =
        database.transactionWithResult {
            requireCurrent(original)
            require(original.template)
            val existing = original.storeId?.let { store ->
                defaultFlyerTarget(shoppingLists(), setOf(store), selectedBranchForStore(store))
            }
            val date = if (original.kind == ListKind.DAY) cz.cartkit.shared.flyer.businessDay(clock.now().toString()) else null
            reuseList(original, original.name, date, existing, copyPhoto)
        }

    private fun reuseList(original: ShoppingList, name: String, date: String?, existing: ShoppingList?,
                          copyPhoto: (ListItem, Uuid) -> ItemPhoto?): TemplateResult {
        val target = existing ?: createShoppingList(name, original.kind, original.storeId, date, original.budgetMinor)
        val source = itemsForList(original.id).sortedWith(compareBy(ListItem::position, ListItem::id))
        val toCopy = if (existing != null) {
            val names = remainingNameKeys(target.id)
            source.filter { names.add(itemNameKey(it.text)) }
        } else source
        if (toCopy.isNotEmpty()) {
            val first = nextPosition(target.id, toCopy.size)
            for ((offset, old) in toCopy.withIndex()) {
                insertListItem(target.id, old.text, ItemSource.MANUAL, first + offset) { new ->
                    new.copy(quantity = old.quantity, unit = old.unit, category = old.category, note = old.note)
                        .withPhoto(old.photoPath?.let { copyPhoto(old, new.id) })
                }
            }
        }
        return TemplateResult(target, toCopy.size, source.size - toCopy.size)
    }

    private fun unmatchedImportItems(preview: ListPreview, targetId: Uuid?): List<SharedItem> {
        val names = targetId?.let(::remainingNameKeys) ?: mutableSetOf()
        return preview.items.filter { item ->
            val key = itemNameKey(item.text)
            if (item.checked) key !in names else names.add(key)
        }
    }

    fun importMatches(preview: ListPreview, targetId: Uuid?) =
        preview.items.size - unmatchedImportItems(preview, targetId).size

    /** Called only after the user confirms the preview. Creation and all appends commit together. */
    fun importList(preview: ListPreview, targetId: Uuid?, fallbackName: String, skipMatches: Boolean = true): ShoppingList =
        database.transactionWithResult {
            require(preview.items.size in 1..ShareLimits.TEXT_ITEMS)
            val target = if (targetId == null) createShoppingList(preview.name?.takeIf { it.isNotBlank() } ?: fallbackName)
                else requireNotNull(queries.readShoppingList(targetId).executeAsOneOrNull())
            requireActiveList(target.id)
            val items = if (skipMatches) unmatchedImportItems(preview, target.id) else preview.items
            if (items.isEmpty()) return@transactionWithResult target
            val first = nextPosition(target.id, items.size)
            for ((offset, item) in items.withIndex()) {
                insertListItem(target.id, item.text, ItemSource.MANUAL, first + offset) {
                    it.copy(quantity = item.quantity, unit = item.unit, checked = item.checked)
                }
            }
            target
        }

    private fun validateItem(item: ListItem) {
        require(FieldLimits.accepts(item) && cleanValue(item.text).isNotBlank())
        require(validAmount(item.quantity, item.unit) && item.flyerRef().valid(item.source))
    }

    private fun validateList(list: ShoppingList) {
        require(FieldLimits.accepts(list))
        require((list.kind == ListKind.STORE) == (list.storeId != null))
        require((list.kind == ListKind.DAY) == (list.date != null))
        list.date?.let { require(listDate(it) != null) }
        list.storeId?.let(::requireActiveStore)
    }

    private fun requireActiveStore(id: Uuid) {
        require(activeStore(id)) {
            "Store must exist and be active"
        }
    }
    private fun activeStore(id: Uuid) = queries.readStore(id).executeAsOneOrNull()?.let { it.deletedAt == null } == true

    private fun writableList(id: Uuid) =
        queries.readShoppingList(id).executeAsOneOrNull()?.let { it.deletedAt == null && !it.archived } == true

    private fun requireActiveList(id: Uuid) {
        require(writableList(id)) {
            "Shopping list must exist and be active"
        }
    }

    // M7 (11)
    private val reminderQueries get() = database.reminderQueries

    fun createReminder(storeId: Uuid, days: Long, minuteOfDay: Long, enabled: Boolean = true): Reminder =
        database.transactionWithResult {
            requireActiveStore(storeId)
            require(ReminderRules.valid(days, minuteOfDay))
            val stamp = now()
            val row = Reminder(Uuid.random(), stamp, stamp, null, 1, storeId, days, minuteOfDay, enabled)
            reminderQueries.insertReminder(row)
            row
        }

    /** A UI draft supplies the revision it displayed. Only the rule fields are writable. */
    fun editReminder(id: Uuid, expectedRev: Long? = null, change: (Reminder) -> Reminder): Reminder =
        database.transactionWithResult {
            val current = reminderQueries.readReminder(id).executeAsOne()
            check(current.deletedAt == null && (expectedRev == null || current.rev == expectedRev))
            val edited = change(current)
            check(edited.id == id && edited.rev == current.rev)
            requireActiveStore(edited.storeId)
            require(ReminderRules.valid(edited.days, edited.minuteOfDay))
            check(reminderQueries.updateReminder(edited.storeId, edited.days, edited.minuteOfDay,
                edited.enabled, nextTime(current.updatedAt, current.rev), id, current.rev).value == 1L)
            reminderQueries.readReminder(id).executeAsOne()
        }

    fun setReminderEnabled(id: Uuid, enabled: Boolean, expectedRev: Long? = null): Reminder =
        editReminder(id, expectedRev) { it.copy(enabled = enabled) }

    fun deleteReminder(id: Uuid, expectedRev: Long? = null) = database.transaction {
        val row = reminderQueries.readReminder(id).executeAsOneOrNull() ?: return@transaction
        if (row.deletedAt != null) return@transaction
        check(expectedRev == null || row.rev == expectedRev)
        check(reminderQueries.deleteReminder(nextTime(row.updatedAt, row.rev), id, row.rev).value == 1L)
    }

    /** Deletes the reminder. Null means that it can no longer have the successor that undo needs. */
    fun deleteReminderForUndo(id: Uuid, expectedRev: Long? = null): ReminderDeletion? = database.transactionWithResult {
        val row = reminderQueries.readReminder(id).executeAsOne()
        check(row.deletedAt == null)
        deleteReminder(id, expectedRev)
        val tombstone = reminderQueries.readReminder(id).executeAsOne()
        if (canAdvanceVersion(tombstone.updatedAt, tombstone.rev, now())) ReminderDeletion(row, tombstone) else null
    }

    fun undoReminderDeletion(deletion: ReminderDeletion): DeletionUndo = database.transactionWithResult {
        val row = deletion.tombstone
        if (reminderQueries.readReminder(row.id).executeAsOneOrNull() != row) return@transactionWithResult DeletionUndo.CHANGED
        if (!activeStore(row.storeId)) return@transactionWithResult DeletionUndo.STORE_GONE
        check(reminderQueries.restoreReminder(nextTime(row.updatedAt, row.rev), row.id, row.rev).value == 1L)
        DeletionUndo.RESTORED
    }

    fun reminders(includeDeleted: Boolean = false): List<Reminder> =
        (if (includeDeleted) reminderQueries.allReminders() else reminderQueries.activeReminders()).executeAsList()

    fun reminderTargets(storeId: Uuid): ReminderTargets? = database.transactionWithResult {
        val store = queries.readStore(storeId).executeAsOneOrNull()
        if (store == null || store.deletedAt != null) return@transactionWithResult null
        ReminderTargets(store, reminderQueries.targetLists(storeId).executeAsList(),
            reminderQueries.targetCounts(storeId).executeAsList().associate { it.listId to it.remaining },
            reminderQueries.targetCards(storeId).executeAsList())
    }
}
