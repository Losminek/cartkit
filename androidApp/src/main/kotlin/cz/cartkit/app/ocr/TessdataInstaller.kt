package cz.cartkit.app.ocr

import cz.cartkit.shared.ocr.OcrFailure
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

internal data class ModelAsset(val language: String, val size: Long, val sha256: String)

internal class TessdataInstaller(
    private val parent: File,
    private val assets: List<ModelAsset> = MODELS,
    private val open: (String) -> InputStream
) {
    fun install(): OcrFailure? = synchronized(installLock) {
        try {
            val dir = File(parent, "tessdata")
            Files.createDirectories(dir.toPath())
            for (asset in assets) {
                val name = asset.language + ".traineddata"
                val target = File(dir, name)
                val marker = File(dir, ".$name.verified")
                fun stamp() = "${asset.sha256} ${target.length()} ${Files.getLastModifiedTime(target.toPath())}"
                if (target.isFile && target.length() == asset.size && asset.size <= 16L * 1024 * 1024) {
                    if (marker.isFile && marker.length() <= 160 && marker.readText() == stamp()) continue
                    if (target.inputStream().use { verify(it, asset) }) {
                        marker.writeText(stamp())
                        continue
                    }
                }
                Files.deleteIfExists(marker.toPath())
                val temp = File.createTempFile(".model-", ".tmp", dir)
                try {
                    val ok = open("tessdata/" + name).use { input ->
                        temp.outputStream().use { output -> verify(input, asset, output::write) }
                    }
                    if (!ok) throw IOException("Model integrity")
                    Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING)
                    marker.writeText(stamp())
                } finally {
                    Files.deleteIfExists(temp.toPath())
                }
            }
            null
        } catch (_: IOException) {
            OcrFailure.ENGINE
        } catch (_: SecurityException) {
            OcrFailure.ENGINE
        }
    }

    private fun verify(input: InputStream, asset: ModelAsset, write: ((ByteArray, Int, Int) -> Unit)? = null): Boolean {
        val hash = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(32 * 1024)
        var size = 0L
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            size += n
            if (size > asset.size || size > 16L * 1024 * 1024) return false
            hash.update(buffer, 0, n)
            write?.invoke(buffer, 0, n)
        }
        return size == asset.size && hash.digest().joinToString("") { "%02x".format(it) } == asset.sha256
    }

    companion object {
        private val installLock = Any()
        val MODELS = listOf(
            ModelAsset("ces", 3795684, "934bcaf97ef3348413263331131c9fa7f55f30db333c711929c124fb635f7e1b"),
            ModelAsset("eng", 4113088, "7d4322bd2a7749724879683fc3912cb542f19906c83bcc1a52132556427170b2")
        )
    }
}
