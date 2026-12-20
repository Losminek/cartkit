package cz.cartkit.app.lists

import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import cz.cartkit.app.BuildConfig
import cz.cartkit.app.MainActivity
import cz.cartkit.app.R
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.media.PhotoProfile
import cz.cartkit.app.media.THUMB_EDGE
import cz.cartkit.app.media.TransferPhotoCodec
import cz.cartkit.shared.backup.ImportLimits
import cz.cartkit.shared.backup.inspectNativeJpeg
import cz.cartkit.shared.backup.sha256
import cz.cartkit.shared.card.PhotoFiles
import cz.cartkit.shared.card.PhotoGroup
import cz.cartkit.shared.list.ShareLimits
import cz.cartkit.shared.list.TextExport
import cz.cartkit.shared.list.cleanValue
import cz.cartkit.shared.list.detailOrder
import cz.cartkit.shared.list.exportText
import cz.cartkit.shared.model.ListItem
import java.io.File
import kotlin.uuid.Uuid

internal sealed interface IncomingList {
    data class Image(val uri: Uri) : IncomingList
    data object InvalidImage : IncomingList
    data class Text(val value: String, val offerItem: Boolean = false) : IncomingList
    data class Open(val id: Uuid?, val quickAdd: Boolean = false) : IncomingList
    data object TooLong : IncomingList
    data object None : IncomingList
}

internal fun plainListText(extra: Any?): IncomingList {
    val value = extra as? CharSequence ?: return IncomingList.None
    if (value.length > ShareLimits.TEXT) return IncomingList.TooLong
    val plain = value.toString()
    return if (plain.length > ShareLimits.TEXT) IncomingList.TooLong else IncomingList.Text(plain)
}

internal fun incomingList(action: String?, mime: String?, hasStream: () -> Boolean, text: () -> Any?): IncomingList {
    if (action != Intent.ACTION_SEND || mime != "text/plain") return IncomingList.None
    return try {
        if (hasStream()) IncomingList.None else plainListText(text())
    } catch (_: RuntimeException) {
        // Includes BadParcelableException when Android unparcels external extras.
        IncomingList.None
    }
}

internal fun activityInput(action: String?, mime: String?, hasStream: () -> Boolean, extra: (String) -> Any?): IncomingList {
    if (action == cz.cartkit.app.lists.widget.OPEN_LIST) return try {
        val id = cz.cartkit.app.lists.widget.canonicalId(extra("listId"))
        IncomingList.Open(id, id != null && (extra("quickAdd") as? Boolean) == true)
    } catch (_: RuntimeException) { IncomingList.None }
    if (action == Intent.ACTION_SEND && mime?.startsWith("image/") == true) return try {
        val uri = extra(Intent.EXTRA_STREAM) as? Uri
        if (uri != null && uri.isExternalImage(BuildConfig.APPLICATION_ID)) IncomingList.Image(uri) else IncomingList.InvalidImage
    } catch (_: RuntimeException) { IncomingList.InvalidImage }
    val input = incomingList(action, mime, hasStream) { extra(Intent.EXTRA_TEXT) }
    if (input !is IncomingList.Text || input.value.any { it in "\r\n\u0085\u2028\u2029" }) return input
    val cleaned = cleanValue(input.value)
    return if (cleaned.length in 1..120) IncomingList.Text(cleaned, offerItem = true) else input
}

internal fun Uri.isExternalImage(packageName: String): Boolean {
    // Android also accepts a user-qualified authority, for example 0@provider.
    val provider = authority?.substringAfterLast('@')
    return scheme == "content" && !provider.isNullOrBlank() && provider != "$packageName.share"
}

@Suppress("DEPRECATION")
internal fun incomingList(intent: Intent): IncomingList = try {
    if (intent.action == Intent.ACTION_SEND && intent.type?.startsWith("image/") == true &&
        (intent.clipData?.itemCount ?: 0) > 1) IncomingList.InvalidImage
    else activityInput(intent.action, intent.type, { intent.hasExtra(Intent.EXTRA_STREAM) }, { intent.extras?.get(it) })
} catch (_: RuntimeException) { IncomingList.None }

internal data class SharedPhoto(val owner: Uuid, val path: String, val hash: String)
internal data class SharePlan(val text: String, val photos: List<SharedPhoto>) {
    val action get() = if (photos.isEmpty()) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE
    val mime get() = if (photos.isEmpty()) "text/plain" else "image/jpeg"
}

internal class ShareLimit(val resource: Int) : Exception()

internal fun planShare(name: String, rows: List<ListItem>, decimalComma: Boolean, attach: Boolean): SharePlan? {
    val exported = when (val result = exportText(name, rows, decimalComma)) {
        TextExport.Empty -> return null
        TextExport.TooMany -> throw ShareLimit(R.string.list_too_many_items)
        TextExport.TooLong -> throw ShareLimit(R.string.list_share_too_long)
        is TextExport.Ready -> result
    }
    val photos = if (attach) detailOrder(rows).mapNotNull { row ->
        if (row.photoSource == cz.cartkit.shared.PhotoSource.FLYER) return@mapNotNull null
        val path = row.photoPath ?: return@mapNotNull null
        row.photoSha256?.let { SharedPhoto(row.id, path, it) }
    } else emptyList()
    return SharePlan(exported.text, photos)
}

class ListShareProvider : FileProvider()

internal data class ShareChooser(val intent: Intent, val warning: Int?, val omittedPhotos: Int)

internal object ShareFiles {
    private const val MAX_SHARES = 16
    private const val MAX_AGE = 24 * 60 * 60 * 1000L
    private var started = false

    @Synchronized fun start(context: Context) {
        if (!started) {
            prune(context.cacheDir.resolve("share"))
            started = true
        }
    }

    private fun prune(root: File, pending: File? = null) {
        val keep = if (pending == null) MAX_SHARES else MAX_SHARES - 1
        val cutoff = System.currentTimeMillis() - MAX_AGE
        root.listFiles()?.filter { it != pending }?.sortedByDescending { it.lastModified() }?.forEachIndexed { index, entry ->
            if (index >= keep || entry.lastModified() < cutoff) check(entry.deleteRecursively())
        }
    }

    /** Called on IO. An old read grant can never address a later copy. */
    @Synchronized fun chooser(context: Context, plan: SharePlan): ShareChooser {
        val root = context.cacheDir.resolve("share")
        val dir = if (plan.photos.isEmpty()) null else {
            root.resolve(Uuid.random().toString()).also { check(it.mkdirs()) }
        }
        try {
            val uris = ArrayList<Uri>()
            if (dir != null) {
                synchronized(CardStorage) {
                    val files = PhotoFiles(CardStorage.mediaRoot(context.applicationContext as android.app.Application))
                    for (photo in plan.photos) {
                        val copy = copyPhoto(files, dir, photo) ?: continue
                        uris += FileProvider.getUriForFile(context, "${context.packageName}.share", copy)
                    }
                }
            }
            if (uris.isEmpty()) dir?.delete() else prune(root, dir)
            val ready = if (uris.isEmpty()) plan.copy(photos = emptyList()) else plan
            val send = Intent(ready.action).setType(ready.mime).putExtra(Intent.EXTRA_TEXT, ready.text)
            if (uris.isNotEmpty()) {
                send.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                send.clipData = ClipData.newRawUri(null, uris.first()).apply {
                    uris.drop(1).forEach { addItem(ClipData.Item(it)) }
                }
                send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(send, null).putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS,
                arrayOf(ComponentName(context, MainActivity::class.java)))
            val warning = when {
                uris.size == plan.photos.size -> null
                uris.isEmpty() -> R.string.list_share_all_photos_skipped
                else -> R.string.list_share_some_photos_skipped
            }
            return ShareChooser(chooser, warning, plan.photos.size - uris.size)
        } catch (failure: Exception) {
            dir?.deleteRecursively()
            throw failure
        }
    }

    private fun copyPhoto(files: PhotoFiles, dir: File, photo: SharedPhoto): File? {
        val copy = dir.resolve("${Uuid.random()}.jpg")
        return try {
            val source = files.resolve(PhotoGroup.ITEM, photo.owner, photo.path)
            if (!source.isFile || source.length() !in 1L..ImportLimits.ENTRY.toLong()) return null
            source.copyTo(copy)
            if (copy.sha256() != photo.hash) {
                copy.delete()
                return null
            }
            TransferPhotoCodec.inspectNativeJpeg(copy, PhotoProfile.ITEM.edge)
            val thumb = files.thumbnail(source)
            require(thumb.canonicalFile == thumb)
            TransferPhotoCodec.inspectNativeJpeg(thumb, THUMB_EDGE)
            copy
        } catch (_: Exception) {
            copy.delete()
            null
        }
    }
}
