package cz.cartkit.app.cards

import cz.cartkit.app.media.PreparedPhoto
import cz.cartkit.shared.card.BarcodeFormat
import cz.cartkit.shared.card.PhotoSlot
import cz.cartkit.shared.card.TileStyle
import cz.cartkit.shared.model.Card
import cz.cartkit.shared.model.Store
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.WeakHashMap
import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The row a draft was started from. Its content is read again before the draft is used. */
internal data class RowVersion(val id: Uuid, val rev: Long, val updatedAt: Long) {
    constructor(card: Card) : this(card.id, card.rev, card.updatedAt)
    constructor(store: Store) : this(store.id, store.rev, store.updatedAt)
}

/** An inferred format follows the typed number, so on its own it is not a change made by the user. */
internal fun Draft.sameContent(other: Draft): Boolean {
    fun Draft.content() = copy(id = Uuid.NIL, original = null, originalStore = null,
        format = if (autoFormat) BarcodeFormat.NONE else format)
    return content() == other.content()
}

internal data class SavedDraft(val draft: Draft, val initial: Draft, val page: Page,
                               val card: RowVersion? = draft.original?.let(::RowVersion),
                               val store: RowVersion? = draft.originalStore?.let(::RowVersion)) {
    val changed get() = !draft.sameContent(initial)
}

/** [lineage] names the draft in a decision of the user. Typing keeps it, a new owner or another draft changes it. */
internal data class StoredDraft(val saved: SavedDraft?, val lineage: Long)

/**
 * The single unfinished card of this process. Memory holds the truth and one writer copies it to disk.
 * [lock] guards memory, the first read and the final rename, so the main thread never waits for data being written.
 * Replacing or removing the draft names the [StoredDraft.lineage] it was decided for, and fails while another editor
 * is saving. The caller then decides again about the draft that is there now.
 */
internal class CardDrafts(private val root: File, dispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
                          private val beforeReplace: () -> Unit = {}) {
    private val file = root.resolve("draft.bin")
    private val photos = root.resolve("photos")
    private val lock = Any()
    /** Held by the writer for a whole write. Never taken by an editor. */
    private val disk = Any()
    @Volatile var loaded = false
        private set
    private var closed = false
    private val holder = MutableStateFlow<Any?>(null)
    /** Only this editor may replace, remove or save the draft. It is set by [start] and [adopt] and never by [publish]. */
    val owner = holder.asStateFlow()
    private val saving = MutableStateFlow<Any?>(null)
    private val editors = WeakHashMap<Any, Draft>()
    /** Photos moved here that no draft refers to yet. */
    private val arriving = mutableSetOf<PreparedPhoto>()
    /** Photos that the file refers to. The draft in memory may already be newer. */
    private var onDisk = emptySet<PreparedPhoto>()
    private var revision = 0L
    private val settled = MutableStateFlow(0L)
    private val mutable = MutableStateFlow(StoredDraft(null, 0))
    val stored = mutable.asStateFlow()
    val saved get() = mutable.value.saved

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val requests = Channel<Unit>(Channel.CONFLATED)
    private val urgent = Channel<Unit>(Channel.CONFLATED)

    init {
        scope.launch {
            for (request in requests) {
                withTimeoutOrNull(COALESCE_MILLIS) { urgent.receive() }
                write()
            }
        }
    }

    /** Reads the file once per process. An unreadable file is removed without a message. */
    fun load(): SavedDraft? = synchronized(lock) {
        if (!loaded) {
            val found = try {
                if (file.isFile) decodeDraft(file.readBytes(), photos) else null
            } catch (_: IOException) { null } catch (_: IllegalArgumentException) { null }
            mutable.value = StoredDraft(found, 0)
            onDisk = found.photos()
            loaded = true
            // The first write also removes photos that the previous process left behind.
            request()
        }
        saved
    }
    private fun SavedDraft?.photos() = this?.draft?.prepared?.values.orEmpty().toSet()

    private fun request() {
        revision++
        requests.trySend(Unit)
    }

    private fun replace(value: SavedDraft?, owner: Any?) {
        holder.value = owner
        mutable.value = StoredDraft(value, mutable.value.lineage + 1)
        request()
    }
    private fun undecided(over: Long) = saving.value != null || mutable.value.lineage != over

    /** Records the current content of the owner. False for an editor that lost the draft: it cannot bring it back. */
    fun publish(editor: Any, value: SavedDraft): Boolean = synchronized(lock) {
        attach(editor, value.draft)
        val owns = holder.value === editor
        if (owns && saved != value) {
            mutable.value = mutable.value.copy(saved = value)
            request()
        }
        owns
    }

    /**
     * Another draft instead of the one named by [over]. A new card has no [value] until its store is chosen.
     * Typing keeps the lineage, so a caller that nobody [asked] is also refused once the draft has changes.
     */
    fun start(editor: Any, over: Long, value: SavedDraft? = null, asked: Boolean = true): Boolean = synchronized(lock) {
        load()
        if (undecided(over) || (!asked && saved?.changed == true)) return false
        value?.let { attach(editor, it.draft) }
        replace(value, editor)
        hurry()
        true
    }

    /** Hands exactly the [expected] draft over to [editor], whoever had it before. */
    fun adopt(editor: Any, value: SavedDraft, expected: SavedDraft): Boolean = synchronized(lock) {
        load()
        if (saving.value != null || saved != expected) return false
        attach(editor, value.draft)
        replace(value, editor)
        true
    }

    /** From now on the photos are kept by the draft that refers to them. */
    private fun attach(editor: Any, draft: Draft) {
        editors[editor] = draft
        arriving -= draft.prepared.values.toSet()
    }

    /** Nobody can take the draft over between this call and [release]. False means that somebody already has. */
    fun reserve(editor: Any): Boolean = synchronized(lock) {
        (holder.value === editor && saving.value == null).also { if (it) saving.value = editor }
    }
    fun release(editor: Any) = synchronized(lock) { if (saving.value === editor) saving.value = null }
    suspend fun awaitSave() { saving.first { it == null } }

    /** The editor saved or discarded its draft. A draft that another editor took over stays. */
    fun finish(editor: Any) = synchronized(lock) {
        editors -= editor
        if (holder.value === editor) replace(null, owner = null) else request()
        hurry()
    }

    /** The editor closed without a decision. The draft waits for its next editor. */
    fun leave(editor: Any) = synchronized(lock) {
        editors -= editor
        if (holder.value === editor) holder.value = null
        request()
        hurry()
    }

    /** Removes the draft named by [over] on an explicit request. */
    fun drop(over: Long): Boolean = synchronized(lock) {
        load()
        if (undecided(over)) return false
        replace(null, owner = null)
        hurry()
        true
    }

    /** Moves a finished photo out of the scratch directory, which the next process empties. */
    fun keep(photo: PreparedPhoto): PreparedPhoto {
        Files.createDirectories(photos.toPath())
        val target = photo.movedTo(photos)
        synchronized(lock) { arriving += target }
        try { photo.move(target) } catch (failure: IOException) {
            discard(target)
            throw failure
        }
        return target
    }

    fun discard(photo: PreparedPhoto) {
        synchronized(lock) { arriving -= photo }
        photo.discard()
    }

    fun hurry() {
        urgent.trySend(Unit)
        requests.trySend(Unit)
    }

    /** Waits until everything recorded before this call has been written, or its write has failed. Requests no write itself. */
    suspend fun flush() {
        val target = synchronized(lock) { revision }
        urgent.trySend(Unit)
        settled.first { it >= target }
    }

    fun close() {
        synchronized(disk) { closed = true }
        scope.cancel()
    }

    private fun write() = synchronized(disk) { if (!closed) writeCurrent() }

    private fun writeCurrent() {
        val (current, target) = synchronized(lock) {
            // onStop can come before the first read. Empty memory must not remove a file nobody has read.
            load()
            mutable.value to revision
        }
        try {
            if (current.saved == null) {
                Files.deleteIfExists(file.toPath())
                synchronized(lock) { onDisk = emptySet() }
            } else replaceFile(current.saved, current.lineage)
            sweep()
        } catch (_: IOException) {
            // The previous file and its photos stay. The next change or onStop tries again.
        }
        settled.value = target
    }

    private fun replaceFile(value: SavedDraft, lineage: Long) {
        Files.createDirectories(root.toPath())
        val next = root.resolve("draft.tmp")
        next.outputStream().use { output ->
            output.write(encodeDraft(value, photos))
            output.fd.sync()
        }
        beforeReplace()
        // Nobody can discard the draft between the check and the rename.
        synchronized(lock) {
            if (mutable.value.lineage == lineage) {
                Files.move(next.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                onDisk = value.photos()
                return
            }
        }
        // Saved, discarded or replaced while its older content was being written. The change has requested another write.
        Files.deleteIfExists(next.toPath())
    }

    private fun sweep() {
        // Listed first: a photo that arrives later is not in the list and cannot be taken for an abandoned one.
        val present = photos.listFiles().orEmpty().map(::PreparedPhoto)
        val keep = synchronized(lock) {
            editors.values.flatMapTo(mutableSetOf()) { it.prepared.values } + saved.photos() + onDisk + arriving
        }
        present.filterNot { it in keep }.forEach { it.discard() }
    }

    private companion object { const val COALESCE_MILLIS = 300L }
}

private const val DRAFT_VERSION = 1

/** Only platform-independent types, so that JVM tests cover the exact format. */
internal fun encodeDraft(value: SavedDraft, photos: File): ByteArray {
    val bytes = ByteArrayOutputStream()
    DataOutputStream(bytes).use { out ->
        // DataOutputStream.writeUTF stops at 64 KiB. Drafts are not validated until they are saved.
        fun text(text: String) { out.writeInt(text.length); out.writeChars(text) }
        fun optional(text: String?) { out.writeBoolean(text != null); text?.let(::text) }
        fun version(row: RowVersion?) {
            out.writeBoolean(row != null)
            row?.let { text(it.id.toString()); out.writeLong(it.rev); out.writeLong(it.updatedAt) }
        }
        fun slots(values: Map<PhotoSlot, String>) {
            out.writeInt(values.size)
            values.forEach { (slot, name) -> text(slot.name); text(name) }
        }
        fun draft(draft: Draft) = with(draft) {
            text(id.toString()); optional(chain); text(name); out.writeLong(color); text(number); text(this.value)
            text(format.name); text(customerNumber); optional(encoding); text(note); text(date); text(tile.name)
            text(barcodeInputMode.name); slots(paths)
            slots(prepared.mapNotNull { (slot, photo) -> photo.nameIn(photos)?.let { slot to it } }.toMap())
        }
        out.writeInt(DRAFT_VERSION)
        text(value.page.name); version(value.card); version(value.store)
        draft(value.draft); draft(value.initial)
    }
    return bytes.toByteArray()
}

/** Rows are not part of the file, so `original` and `originalStore` are empty until the database is read. */
internal fun decodeDraft(bytes: ByteArray, photos: File): SavedDraft {
    val input = ByteArrayInputStream(bytes)
    return DataInputStream(input).use { data ->
        fun text(): String {
            val length = data.readInt()
            require(length in 0..input.available() / 2)
            return CharArray(length) { data.readChar() }.concatToString()
        }
        fun optional() = if (data.readBoolean()) text() else null
        fun version() = if (data.readBoolean()) RowVersion(Uuid.parse(text()), data.readLong(), data.readLong()) else null
        fun slots(): Map<PhotoSlot, String> {
            val count = data.readInt()
            require(count in 0..PhotoSlot.entries.size)
            return (0 until count).associate { PhotoSlot.valueOf(text()) to text() }
        }
        fun draft() = Draft(id = Uuid.parse(text()), chain = optional(), name = text(), color = data.readLong(),
            number = text(), value = text(), format = BarcodeFormat.valueOf(text()), customerNumber = text(),
            encoding = optional(), note = text(), date = text(), tile = TileStyle.valueOf(text()),
            barcodeInputMode = BarcodeInputMode.valueOf(text()), paths = slots(),
            prepared = slots().mapValues { (_, name) ->
                require(name.isNotEmpty() && name != ".." && name != "." && File(name).name == name)
                PreparedPhoto(photos.resolve(name))
            })
        require(data.readInt() == DRAFT_VERSION)
        val page = Page.valueOf(text()).also { require(it == Page.METHOD || it == Page.FORM) }
        val card = version()
        val store = version()
        SavedDraft(draft(), draft(), page, card, store).also { require(input.available() == 0) }
    }
}
