package cz.cartkit.shared.chain

enum class RasterType { PNG, JPEG, WEBP }

enum class TileImage { INITIAL, LOGO, FRONT, CUSTOM }

fun tileImage(style: String, known: Boolean, enabled: Boolean, cached: Boolean,
    front: Boolean, custom: Boolean): TileImage = when {
    style == "AUTO" && known && enabled && cached -> TileImage.LOGO
    style == "PHOTO" && front -> TileImage.FRONT
    style == "CUSTOM" && custom -> TileImage.CUSTOM
    else -> TileImage.INITIAL
}

object LogoPolicy {
    private val label = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
    private val numericPart = Regex("(?:[0-9]+|0x[0-9a-f]*)")

    internal fun isDnsName(host: String): Boolean {
        val labels = host.split('.')
        return labels.all(label::matches) && labels.last().any { it in 'a'..'z' } &&
            !labels.all(numericPart::matches)
    }

    fun type(bytes: ByteArray): RasterType? {
        fun starts(offset: Int, vararg signature: Int) = signature.indices.all {
            bytes.getOrNull(offset + it)?.toInt()?.and(255) == signature[it]
        }
        return when {
            starts(0, 137, 80, 78, 71, 13, 10, 26, 10) -> RasterType.PNG
            starts(0, 255, 216, 255) -> RasterType.JPEG
            starts(0, 82, 73, 70, 70) && starts(8, 87, 69, 66, 80) -> RasterType.WEBP
            else -> null
        }
    }
}
