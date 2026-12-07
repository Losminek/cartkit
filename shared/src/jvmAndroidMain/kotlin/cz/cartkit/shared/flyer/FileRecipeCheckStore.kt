package cz.cartkit.shared.flyer

import java.io.FileOutputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.READ
import kotlinx.serialization.json.Json

/** Volající serializuje čtení a zápis zámkem plánovače. Chybu dekódování plánovač pod zámkem nahradí časově omezeným odstupem. */
class FileRecipeCheckStore(private val directory: Path) : RecipeCheckStore {
    private val path = directory.resolve("state.json")

    override fun read(): RecipeCheckState =
        if (Files.notExists(path, NOFOLLOW_LINKS)) RecipeCheckState()
        else {
            val bytes = try { path.bounded(4096) } catch (e: BundleException) {
                if (e.reason == BundleError.LIMIT) throw DamagedCheckState()
                throw e
            }
            try { Json.decodeFromString<RecipeCheckState>(bytes.decodeToString(throwOnInvalidSequence = true)) }
            catch (_: IllegalArgumentException) { throw DamagedCheckState() }
            catch (_: java.nio.charset.CharacterCodingException) { throw DamagedCheckState() }
        }

    override fun write(state: RecipeCheckState) {
        Files.createDirectories(directory)
        val tmp = Files.createTempFile(directory, "check-", ".tmp")
        try {
            FileOutputStream(tmp.toFile()).use {
                it.write(Json.encodeToString(RecipeCheckState.serializer(), state).encodeToByteArray())
                it.fd.sync()
            }
            Files.move(tmp, path, ATOMIC_MOVE, REPLACE_EXISTING)
            FileChannel.open(directory, READ).use { it.force(true) }
        } finally { Files.deleteIfExists(tmp) }
    }
}
