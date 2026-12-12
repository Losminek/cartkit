package cz.cartkit.app.cards

import android.app.Application
import android.content.ClipData
import android.content.Intent
import android.util.Log
import androidx.core.content.FileProvider
import cz.cartkit.app.media.TransferPhotoCodec
import cz.cartkit.shared.backup.DataSnapshot
import cz.cartkit.shared.backup.NativeZipFormat
import cz.cartkit.shared.card.StoreCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import kotlin.time.Clock
import kotlin.uuid.Uuid

/** One coroutine owns the scratch directory until the detail confirms, dismisses or leaves. */
internal suspend fun shareCard(
    app: Application,
    row: StoreCard,
    confirm: suspend (omittedPhotos: Int) -> Boolean,
    openChooser: (Intent) -> Unit,
) = withContext(Dispatchers.IO) {
    val scratch = Files.createTempDirectory(CardStorage.photoScratch(app).toPath(), "share-").toFile()
    try {
        val archive = scratch.resolve("card.zip")
        val omitted = exportCard(app, row, scratch, archive)
        if (!withContext(Dispatchers.Main.immediate) { confirm(omitted) }) return@withContext

        val directory = app.cacheDir.resolve("card-share")
        Files.createDirectories(directory.toPath())
        cleanSharedCards(app)
        // The receiver's 24 hours start at confirmation, even after a long-open dialog.
        check(archive.setLastModified(System.currentTimeMillis()))
        val target = directory.resolve("CartKit-${Uuid.random()}.zip")
        Files.move(archive.toPath(), target.toPath())
        var opened = false
        try {
            val chooser = cardChooser(app, target)
            withContext(Dispatchers.Main.immediate) {
                openChooser(chooser)
                opened = true
            }
        } finally {
            if (!opened) Files.deleteIfExists(target.toPath())
        }
    } finally {
        deleteShareDraft(scratch)
    }
}

internal fun deleteShareDraft(draft: File) {
    val deleted = try { draft.deleteRecursively() } catch (_: SecurityException) { false }
    if (!deleted) Log.w("CardSharing", "Share draft cleanup incomplete")
}

private fun exportCard(app: Application, row: StoreCard, scratch: File, archive: File): Int =
    synchronized(CardStorage) {
        val repo = CardStorage.repository(app)
        val card = repo.cards().single { it.id == row.card.id }
        val store = repo.stores().single { it.id == card.storeId }
        check(card == row.card && store == row.store)
        val version = app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty()
        val snapshot = DataSnapshot(
            stores = listOf(store.copy(latitude = null, longitude = null, favorite = false, position = 0)),
            cards = listOf(card.copy(lastUsedAt = null, favorite = false, position = 0)),
        )
        NativeZipFormat(TransferPhotoCodec, Clock.System).export(snapshot, CardStorage.mediaRoot(app),
            scratch, archive, version)
    }

private fun cardChooser(app: Application, target: File): Intent {
    val uri = FileProvider.getUriForFile(app, "${app.packageName}.share", target)
    val send = Intent(Intent.ACTION_SEND).setType("application/zip").putExtra(Intent.EXTRA_STREAM, uri).apply {
        clipData = ClipData.newRawUri(null, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    return Intent.createChooser(send, null)
}

// Give receivers time to open a previous chooser result, even across a process restart.
internal fun cleanSharedCards(app: Application) {
    val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
    app.cacheDir.resolve("card-share").listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
}
