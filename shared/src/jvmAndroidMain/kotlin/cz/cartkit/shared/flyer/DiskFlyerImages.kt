package cz.cartkit.shared.flyer

import cz.cartkit.shared.crypto.sha256
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** The root is filesDir/flyers. Only the trusted chain ID and a digest enter the filesystem. */
class DiskFlyerImages(private val root: Path) : FlyerImageFiles {
    private val filename = Regex("[0-9a-f]{64}\\.img|page-composite-[0-9a-f]{64}-[0-9a-f]{64}\\.img|page-[A-Za-z0-9-]+\\.tmp")
    override fun path(chain: String, url: String): String {
        require(chain in IN_APP_FLYER_CHAINS)
        return chain + "/" + sha256(UrlPolicy(chain).safeUrl(url).encodeToByteArray()).toHexString() + ".img"
    }

    private fun resolve(relative: String): Path {
        val parts = relative.split('/')
        require(parts.size == 2 && parts[0] in IN_APP_FLYER_CHAINS && filename.matches(parts[1]))
        val directory = root.resolve(parts[0])
        require(!Files.isSymbolicLink(root) && !Files.isSymbolicLink(directory))
        return directory.resolve(parts[1])
    }

    override fun sizes(): Map<String, Long> = buildMap {
        require(!Files.isSymbolicLink(root))
        for (chain in IN_APP_FLYER_CHAINS) {
            val directory = root.resolve(chain)
            if (!Files.isDirectory(directory, NOFOLLOW_LINKS)) continue
            Files.newDirectoryStream(directory).use { entries ->
                for (file in entries) {
                    val name = file.fileName.toString()
                    if (filename.matches(name) && Files.isRegularFile(file, NOFOLLOW_LINKS))
                        put("$chain/$name", Files.size(file))
                }
            }
        }
    }

    override fun read(path: String): ByteArray? {
        val file = resolve(path)
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || Files.size(file) > PAGE_IMAGE_BYTES) return null
        return Files.newInputStream(file, NOFOLLOW_LINKS).use { cz.cartkit.shared.net.readLimited(it, PAGE_IMAGE_BYTES) }
    }

    override fun remove(path: String) { Files.deleteIfExists(resolve(path)) }

    override fun write(path: String, bytes: ByteArray) {
        require(bytes.size <= PAGE_IMAGE_BYTES)
        val target = resolve(path)
        Files.createDirectories(target.parent)
        val tmp = Files.createTempFile(target.parent, "page-", ".tmp")
        try {
            Files.write(tmp, bytes)
            Files.move(tmp, target, ATOMIC_MOVE, REPLACE_EXISTING)
        } finally { Files.deleteIfExists(tmp) }
    }
}
