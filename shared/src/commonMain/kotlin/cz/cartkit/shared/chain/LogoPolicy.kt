package cz.cartkit.shared.chain

fun interface LogoUrlSource { fun url(chainId: String): String? }

data class LogoAttempt(val next: Long = 0, val failures: Long = 0, val notFound: Long = 0)

enum class LogoResult { SUCCESS, NOT_FOUND, OTHER_RESPONSE, CONTACTED_FAILURE, OFFLINE }
data class LogoOutcome(val attempt: LogoAttempt, val remove: Boolean)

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
    const val MAX_BYTES = 256 * 1024
    const val DAY = 86_400_000L
    private val label = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
    private val numericPart = Regex("(?:[0-9]+|0x[0-9a-f]*)")

    internal fun isDnsName(host: String): Boolean {
        val labels = host.split('.')
        return labels.all(label::matches) && labels.last().any { it in 'a'..'z' } &&
            !labels.all(numericPart::matches)
    }

    fun allowed(scheme: String, host: String, port: Int, userInfo: Boolean, hosts: Set<String>): Boolean =
        scheme == "https" && port == 443 && !userInfo && host in hosts && isDnsName(host)

    fun outcome(now: Long, prior: LogoAttempt, result: LogoResult): LogoOutcome {
        val failures = if (result == LogoResult.OFFLINE) prior.failures.coerceIn(0, 2) + 1 else 0
        val delay = if (failures in 1..2) DAY else 30 * DAY
        val notFound = when (result) {
            LogoResult.SUCCESS -> 0
            LogoResult.NOT_FOUND -> prior.notFound.coerceIn(0, 1) + 1
            else -> prior.notFound
        }
        return LogoOutcome(LogoAttempt(now + delay, failures, notFound),
            remove = result == LogoResult.NOT_FOUND && notFound == 2L)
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
