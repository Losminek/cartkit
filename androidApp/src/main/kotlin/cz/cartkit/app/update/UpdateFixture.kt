package cz.cartkit.app.update

import cz.cartkit.shared.update.*
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException

/** Chybějící fixture povolí síť. Chybná nebo nečitelná fixture je dokončený neúspěch. */
internal suspend fun checkWithFixture(file: File, urls: UpdateUrls, http: UpdateHttp): CheckResult {
    try {
        return Files.newInputStream(file.toPath()).use { input ->
            val buffer = ByteArray(UPDATE_MAX_BYTES + 1)
            var size = 0
            while (size < buffer.size) {
                val count = input.read(buffer, size, buffer.size - size)
                if (count < 0) break
                size += count
            }
            readUpdateBody(buffer.copyOf(size), urls, null)
        }
    } catch (_: NoSuchFileException) {
        // Ruční kontrola bez fixture použije stejné zdroje jako release.
    } catch (_: IOException) {
        return CheckResult.Failed(UpdateError.DOCUMENT)
    }
    return checkForUpdate(urls, http)
}
