package cz.cartkit.shared.list

import cz.cartkit.shared.PhotoSource
import cz.cartkit.shared.ShoppingRepository
import cz.cartkit.shared.backup.sha256
import cz.cartkit.shared.card.PhotoFiles
import cz.cartkit.shared.card.PhotoGroup
import cz.cartkit.shared.card.PhotoSlot
import cz.cartkit.shared.model.ListItem
import cz.cartkit.shared.model.ShoppingList
import java.io.File
import java.nio.file.Files
import kotlin.uuid.Uuid


fun itemCleanupDue(last: Long?, now: Long) =
    last == null || (now >= Long.MIN_VALUE + CLEAN_INTERVAL_MS && last <= now - CLEAN_INTERVAL_MS)

/** All operations run under the caller's media lock, including the DB change. */
class ItemPhotos(root: File) {
    private val files = PhotoFiles(root)

    fun exists(row: ListItem): Boolean {
        val path = row.photoPath ?: return false
        val main = try {
            files.resolve(PhotoGroup.ITEM, row.id, path)
        } catch (_: IllegalArgumentException) {
            return false
        }
        val thumb = files.thumbnail(main)
        return path.removeSuffix(".jpg") + "-thumb.jpg" == row.thumbnailPath &&
            main.isFile && thumb.canonicalFile == thumb && thumb.isFile
    }

    private fun publish(owner: Uuid, image: File, thumbnail: File, source: PhotoSource): ItemPhoto {
        val hash = image.sha256()
        val path = files.publish(PhotoGroup.ITEM, owner, PhotoSlot.ITEM, image, thumbnail)
        return ItemPhoto(path, path.removeSuffix(".jpg") + "-thumb.jpg", hash, source)
    }

    private fun discard(owner: Uuid, path: String) {
        val main = files.resolve(PhotoGroup.ITEM, owner, path)
        Files.deleteIfExists(files.thumbnail(main).toPath())
        Files.deleteIfExists(main.toPath())
    }

    // The row already references its new pair. Daily collection retries an interrupted cleanup.
    private fun discardOld(original: ListItem) {
        try {
            original.photoPath?.let { discard(original.id, it) }
        } catch (_: java.io.IOException) { }
        catch (_: SecurityException) { }
        catch (_: IllegalArgumentException) { }
    }

    fun flyerCrop(image: File, thumbnail: File, release: () -> Unit): FlyerItemPhoto = object : FlyerItemPhoto {
        override fun releasePrepared() {
            // A scratch cleanup failure must not turn a committed item into a retry.
            try { release() } catch (_: java.io.IOException) { } catch (_: SecurityException) { }
        }
        override fun publish(owner: Uuid) = this@ItemPhotos.publish(owner, image, thumbnail, PhotoSource.FLYER)
        override fun discard(owner: Uuid, photo: ItemPhoto) = this@ItemPhotos.discard(owner, photo.path)
    }

    fun replace(repo: ShoppingRepository, original: ListItem, image: File, thumbnail: File, source: PhotoSource): ListItem {
        val photo = publish(original.id, image, thumbnail, source)
        val row = try {
            repo.editListItem(original.id, original) { it.withPhoto(photo) }
        } catch (failure: Exception) {
            discard(original.id, photo.path)
            throw failure
        }
        discardOld(original)
        return row
    }

    fun remove(repo: ShoppingRepository, original: ListItem): ListItem {
        val row = repo.editListItem(original.id, original) { it.withPhoto(null) }
        discardOld(original)
        return row
    }

    fun add(repo: ShoppingRepository, listId: Uuid, item: SharedItem, category: String?, image: File,
            thumbnail: File, source: PhotoSource, allowDuplicate: Boolean = true): ListItem {
        var published: Pair<Uuid, ItemPhoto>? = null
        try {
            return repo.addListItem(listId, item.text, allowDuplicate) { new ->
                val photo = publish(new.id, image, thumbnail, source)
                published = new.id to photo
                new.copy(quantity = item.quantity, unit = item.unit, category = category, checked = item.checked).withPhoto(photo)
            }.item
        } catch (failure: Exception) {
            published?.let { (id, photo) -> discard(id, photo.path) }
            throw failure
        }
    }

    /** Create the destination and item together. Undo a published pair on transaction failure. */
    fun addManual(repo: ShoppingRepository, target: Uuid?, name: String, price: Long?,
                  image: File?, thumbnail: File?, allowDuplicate: Boolean = image != null, createList: () -> ShoppingList): AddedItem {
        require((image == null) == (thumbnail == null))
        var published: Pair<Uuid, ItemPhoto>? = null
        try {
            return repo.listTransaction {
                val list = target ?: createList().id
                repo.addListItem(list, name, allowDuplicate) { row ->
                    val photo = image?.let { publish(row.id, it, requireNotNull(thumbnail), PhotoSource.GALLERY) }
                    if (photo != null) published = row.id to photo
                    row.copy(offerPriceMinor = price).withPhoto(photo)
                }
            }
        } catch (failure: Exception) {
            published?.let { (id, photo) -> discard(id, photo.path) }
            throw failure
        }
    }

    fun reuse(repo: ShoppingRepository, original: ShoppingList, name: String, date: String?,
              readableThumbnail: (File) -> Boolean, onMissingPhoto: () -> Unit = {}): ShoppingList =
        withCopies(readableThumbnail, onMissingPhoto) { repo.reuseList(original, name, date, it) }

    fun saveAsTemplate(repo: ShoppingRepository, original: ShoppingList, name: String, replace: ShoppingList?,
                       readableThumbnail: (File) -> Boolean, onMissingPhoto: () -> Unit = {}): ShoppingList =
        withCopies(readableThumbnail, onMissingPhoto) { repo.saveAsTemplate(original, name, replace, it) }

    fun createFromTemplate(repo: ShoppingRepository, original: ShoppingList, readableThumbnail: (File) -> Boolean,
                           onMissingPhoto: () -> Unit = {}): TemplateResult =
        withCopies(readableThumbnail, onMissingPhoto) { repo.createFromTemplate(original, it) }

    private fun <T> withCopies(readableThumbnail: (File) -> Boolean, onMissingPhoto: () -> Unit,
                               operation: ((ListItem, Uuid) -> ItemPhoto?) -> T): T {
        val copies = mutableListOf<Pair<Uuid, ItemPhoto>>()
        try {
            return operation { old, newId ->
                val image = try {
                    if (!exists(old)) null else files.resolve(PhotoGroup.ITEM, old.id, requireNotNull(old.photoPath))
                        .takeIf { it.sha256() == old.photoSha256 }
                        ?.takeIf { readableThumbnail(files.thumbnail(it)) }
                } catch (_: java.io.IOException) { null }
                if (image == null) {
                    onMissingPhoto()
                    null
                } else {
                    publish(newId, image, files.thumbnail(image), requireNotNull(old.photoSource)).also {
                        copies += newId to it
                    }
                }
            }
        } catch (failure: Exception) {
            copies.forEach { (id, photo) -> discard(id, photo.path) }
            throw failure
        }
    }

    fun collect(items: List<ListItem>, now: Long) {
        val keep = items.filter { row ->
            row.deletedAt?.let { now < Long.MIN_VALUE + PHOTO_GRACE_MS || it > now - PHOTO_GRACE_MS } ?: true
        }.mapNotNullTo(mutableSetOf()) { it.photoPath }
        files.collect(PhotoGroup.ITEM, keep)
    }
}
