@file:OptIn(kotlin.time.ExperimentalTime::class)

package cz.cartkit.shared.flyer

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.io.InputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.*

internal fun InputStream.bounded(max: Int): ByteArray = use { stream ->
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val n = stream.read(buffer, 0, minOf(buffer.size, max - out.size() + 1))
        if (n < 0) break
        need(out.size() + n <= max, BundleError.LIMIT)
        out.write(buffer, 0, n)
    }
    out.toByteArray()
}

internal fun Path.bounded(max: Int): ByteArray {
    need(Files.isRegularFile(this, NOFOLLOW_LINKS), BundleError.COMPLETENESS)
    return Files.newInputStream(this, NOFOLLOW_LINKS).bounded(max)
}

internal fun directoryFiles(dir: Path): Map<String, ByteArray> {
    val result = mutableMapOf<String, ByteArray>()
    var total = 0
    Files.newDirectoryStream(dir).use { paths ->
        for (path in paths) {
            val name = path.fileName.toString()
            if (name == "manifest.json" || name == "manifest.sig") continue
            checkPath(name)
            need(result.size < BUNDLE_FILES, BundleError.LIMIT)
            val bytes = path.bounded(minOf(RECIPE_BYTES, BUNDLE_BYTES - total))
            total += bytes.size
            result[name] = bytes
        }
    }
    return result
}

/** root je soukromý adresář aplikace vyhrazený receptům. */
class FileRecipeStorage internal constructor(
    private val root: Path,
    private val beforeOperation: (String, Path) -> Unit = { _, _ -> },
    private val syncDir: (Path) -> Unit,
) : RecipeStorage {
    constructor(root: Path) : this(root, syncDir = { dir -> FileChannel.open(dir, READ).use { it.force(true) } })

    private companion object { val processLock = Any() }

    override fun <T> locked(action: RecipeTransaction.() -> T): T = synchronized(processLock) {
        Files.createDirectories(root)
        FileChannel.open(root.resolve("lock"), CREATE, WRITE).use { channel ->
            channel.lock().use { Transaction(root, beforeOperation, syncDir).action() }
        }
    }

    private class Transaction(val root: Path, val before: (String, Path) -> Unit,
                              val forceDirectory: (Path) -> Unit) : RecipeTransaction {
        private fun syncDir(dir: Path) {
            before("syncDir", dir)
            forceDirectory(dir)
        }
        private fun move(from: Path, to: Path, replace: Boolean = false) {
            before("move", to)
            if (replace) Files.move(from, to, ATOMIC_MOVE, REPLACE_EXISTING)
            else Files.move(from, to, ATOMIC_MOVE)
        }

        // Viditelné jsou pouze kompletně publikované generace. Jméno vyjadřuje
        // pořadí lokálních commitů, takže lze obnovit i stejné vydání po poškození.
        private fun published(): Map<Long, Path> = buildMap {
            Files.newDirectoryStream(root, "published-*").use { paths ->
                for (path in paths) {
                    val number = path.fileName.toString().removePrefix("published-").toLongOrNull()
                    if (number != null && number > 0 && path.fileName.toString() == "published-$number")
                        put(number, path)
                }
            }
        }
        private fun active(): Path? = published().maxByOrNull { it.key }?.value?.also {
            need(Files.isDirectory(it, NOFOLLOW_LINKS), BundleError.STORAGE)
        }
        override fun envelope(): Envelope? = active()?.resolve("release")?.let {
            Envelope(it.resolve("manifest.json").bounded(MANIFEST_BYTES), it.resolve("manifest.sig").bounded(SIGNATURE_BYTES))
        }
        override fun files() = directoryFiles(checkNotNull(active()).resolve("release"))
        private val checkpoint = root.resolve("accepted")
        private val next = root.resolve("accepted.next")
        private val pending = root.resolve("pending")

        private fun readReceipt(path: Path): ReleaseBoundary {
            before("readReceipt", path)
            // Attribute probing with isRegularFile alone conceals permission/IO errors.
            val attributes = Files.readAttributes(path, java.nio.file.attribute.BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            need(attributes.isRegularFile, BundleError.STORAGE)
            val parts = Files.newInputStream(path, NOFOLLOW_LINKS).bounded(MANIFEST_BYTES).decodeToString().split('\n')
            need(parts.size == 3 && digestPattern.matches(parts[1]), BundleError.STORAGE)
            val sequence = parts[0].toLongOrNull() ?: throw BundleException(BundleError.STORAGE)
            need(sequence >= 1, BundleError.STORAGE)
            issuedInstant(parts[2])
            return ReleaseBoundary(sequence, parts[1], parts[2])
        }

        override fun boundary(): StoredBoundary {
            var damaged = false
            var incomplete = false
            fun read(path: Path): ReleaseBoundary? = try { readReceipt(path) }
                catch (_: java.nio.file.NoSuchFileException) { damaged = true; null }
                catch (_: IOException) { incomplete = true; null }
                catch (_: BundleException) { damaged = true; null }
            val external = if (Files.notExists(checkpoint, NOFOLLOW_LINKS)) null else read(checkpoint)
            var highest = external
            val committedNext = Files.notExists(pending) && Files.exists(next)
            fun include(receipt: ReleaseBoundary?) {
                if (receipt != null && receipt.sequence > (highest?.sequence ?: 0L)) highest = receipt
            }
            if (committedNext) include(read(next))
            val generations = when (val entries = checked { published() }) {
                is BundleResult.Ok -> entries.value
                is BundleResult.Rejected -> return StoredBoundary(highest, scan = ReceiptScan.INCOMPLETE)
            }
            var missingActiveReceipt = false
            val latest = generations.keys.maxOrNull()
            for ((number, dir) in generations.toSortedMap(reverseOrder())) {
                if (Files.isDirectory(dir, NOFOLLOW_LINKS)) {
                    val receipt = read(dir.resolve("accepted"))
                    if (number == latest && receipt == null) missingActiveReceipt = true
                    include(receipt)
                } else damaged = true
            }
            val scan = when {
                incomplete -> ReceiptScan.INCOMPLETE
                damaged -> ReceiptScan.DAMAGED_RECEIPT
                else -> ReceiptScan.COMPLETE
            }
            return StoredBoundary(highest, highest != external || missingActiveReceipt || committedNext, scan)
        }

        private fun write(path: Path, bytes: ByteArray) {
            FileChannel.open(path, CREATE_NEW, WRITE, NOFOLLOW_LINKS).use { channel ->
                val buffer = ByteBuffer.wrap(bytes)
                while (buffer.hasRemaining()) channel.write(buffer)
                channel.force(true)
            }
        }
        private fun boundaryBytes(b: ReleaseBoundary) = listOf(b.sequence.toString(), b.manifestSha256, b.issuedAt)
            .joinToString("\n").encodeToByteArray()

        override fun activate(bytes: BundleBytes, boundary: ReleaseBoundary): List<BundleError> {
            val published = published()
            val current = published.keys.maxOrNull() ?: 0L
            need(current < Long.MAX_VALUE, BundleError.STORAGE)
            // Před změnou existence pending musí být starý záměr vyřešený na disku.
            // Bez pending už byl commitnutý. S pending ho lze bezpečně opustit.
            if (Files.exists(next)) {
                if (Files.notExists(pending)) {
                    val scan = boundary()
                    need(scan.scan != ReceiptScan.INCOMPLETE, BundleError.STORAGE)
                    val previous = scan.highest ?: throw BundleException(BundleError.STORAGE)
                    replaceReceipt(checkpoint, previous)
                }
                Files.delete(next)
                syncDir(root)
            }
            discard(pending)
            val release = pending.resolve("release")
            Files.createDirectories(release)
            write(release.resolve("manifest.json"), bytes.envelope.manifest)
            write(release.resolve("manifest.sig"), bytes.envelope.signature)
            for ((path, data) in bytes.files) { checkPath(path); write(release.resolve(path), data) }
            syncDir(release)
            write(pending.resolve("accepted"), boundaryBytes(boundary))
            syncDir(pending)
            syncDir(root) // pending musí přežít pád ještě před vytvořením záměru.
            replaceReceipt(next, boundary)
            move(pending, root.resolve("published-" + (current + 1)))
            // Nepřítomnost pending nyní potvrzuje commit i při ztrátě celé nové generace.
            val firstSync = checked { syncDir(root) }
            val finalized = checked {
                if (firstSync is BundleResult.Rejected) syncDir(root)
                move(next, checkpoint, replace = true)
                syncDir(root)
                for ((n, path) in published) if (n < current) discard(path)
            }
            return if (firstSync is BundleResult.Rejected || finalized is BundleResult.Rejected)
                listOf(BundleError.STORAGE) else emptyList()
        }

        private fun discard(dir: Path) {
            if (Files.notExists(dir, NOFOLLOW_LINKS)) return
            // walk ve výchozím nastavení nesleduje symlinky.
            Files.walk(dir).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
        }
        private fun replaceReceipt(path: Path, boundary: ReleaseBoundary) {
            val tmp = path.resolveSibling(path.fileName.toString() + ".tmp")
            Files.deleteIfExists(tmp) // Under the storage lock. Unlinks stale symlinks themselves.
            write(tmp, boundaryBytes(boundary))
            move(tmp, path, replace = true)
            syncDir(path.parent)
        }

        override fun discardGenerations(floor: ReleaseBoundary) {
            repairBoundary(floor, null)
            // Keep the latest pointer until older generations are gone. The independent
            // floor is durable before losing any generation receipt.
            for (path in published().toSortedMap().values) discard(path)
            syncDir(root)
        }

        override fun repairBoundary(boundary: ReleaseBoundary, verifiedActive: ReleaseBoundary?) {
            // Volající spočítal maximum všech čitelných hranic pod týmž zámkem.
            fun validReceipt(path: Path): ReleaseBoundary? = try { readReceipt(path) }
                catch (_: java.nio.file.NoSuchFileException) { null }
                catch (_: BundleException) { null }
            val external = validReceipt(checkpoint)
            if (external != null) need(external.sequence <= boundary.sequence, BundleError.OLDER)
            if (external != boundary) replaceReceipt(checkpoint, boundary)
            if (Files.notExists(pending) && Files.exists(next)) {
                syncDir(root)
                Files.delete(next)
                syncDir(root)
            }
            if (verifiedActive != null) {
                val receipt = checkNotNull(active()).resolve("accepted")
                if (validReceipt(receipt) != verifiedActive)
                    replaceReceipt(receipt, verifiedActive)
            }
        }
    }
}
