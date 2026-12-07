package cz.cartkit.shared.list

import cz.cartkit.shared.PhotoSource
import cz.cartkit.shared.model.ListItem

data class ItemPhoto(val path: String, val thumbnail: String, val sha256: String, val source: PhotoSource)

const val CLEAN_INTERVAL_MS = 24 * 60 * 60 * 1000L
const val PHOTO_GRACE_MS = 7 * CLEAN_INTERVAL_MS

fun ListItem.withPhoto(photo: ItemPhoto?) = copy(photoPath = photo?.path, thumbnailPath = photo?.thumbnail,
    photoSha256 = photo?.sha256, photoSource = photo?.source)

enum class UndoResult { RESTORED, RESTORED_WITHOUT_PHOTO, UNAVAILABLE }
class StaleListDraft : IllegalStateException()
