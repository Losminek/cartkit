package cz.cartkit.shared.card

import java.io.File
import java.nio.file.Files
import kotlin.uuid.Uuid

enum class PhotoGroup(val directory: String) { CARD("cards"), ITEM("items") }
enum class PhotoSlot { FRONT, BACK, CUSTOM, ITEM }

/** Immutable file pairs. The database switches the reference after both writes succeed. */
class PhotoFiles(directory: File) {
    private val root = directory.canonicalFile
    fun newPath(group: PhotoGroup, owner: Uuid, slot: PhotoSlot): String {
        require((group == PhotoGroup.ITEM) == (slot == PhotoSlot.ITEM))
        return "${group.directory}/$owner/${slot.name.lowercase()}-${Uuid.random()}.jpg"
    }

    fun resolve(group: PhotoGroup, owner: Uuid, relative: String): File {
        val parts = relative.split('/')
        require(parts.size == 3 && parts[0] == group.directory && parts[1] == owner.toString())
        val allowed = if (group == PhotoGroup.ITEM) listOf(PhotoSlot.ITEM)
            else listOf(PhotoSlot.FRONT, PhotoSlot.BACK, PhotoSlot.CUSTOM)
        val name = parts[2]
        val slot = allowed.firstOrNull { name.startsWith(it.name.lowercase() + "-") }
        require(slot != null && name.endsWith(".jpg"))
        val uuid = name.removePrefix(slot.name.lowercase() + "-").removeSuffix(".jpg")
        require(Uuid.parse(uuid).toString() == uuid)
        val file = File(root.canonicalFile, relative)
        require(file.canonicalFile == file)
        return file
    }

    fun thumbnail(photo: File) = File(photo.parentFile, photo.nameWithoutExtension + "-thumb.jpg")

    fun publish(group: PhotoGroup, owner: Uuid, slot: PhotoSlot, image: File, thumb: File): String {
        val path = newPath(group, owner, slot)
        val target = resolve(group, owner, path)
        Files.createDirectories(target.toPath().parent)
        val small = thumbnail(target)
        try {
            Files.copy(image.toPath(), target.toPath())
            Files.copy(thumb.toPath(), small.toPath())
            return path
        } catch (failure: Exception) {
            target.delete()
            small.delete()
            throw failure
        }
    }

    /** Caller holds the writer lock. Also recovers files from an interrupted publication. */
    fun collect(group: PhotoGroup, references: Set<String>) {
        val keep = references.flatMap { listOf(it, it.removeSuffix(".jpg") + "-thumb.jpg") }.toSet()
        val directory = File(root, group.directory)
        if (!directory.exists()) return
        directory.walkBottomUp().onEnter { it.canonicalFile == it.absoluteFile }.forEach { file ->
            if (file.isFile && file.relativeTo(root).invariantSeparatorsPath !in keep) Files.delete(file.toPath())
            if (file.isDirectory && file.list()?.isEmpty() == true) file.delete()
        }
    }
}
