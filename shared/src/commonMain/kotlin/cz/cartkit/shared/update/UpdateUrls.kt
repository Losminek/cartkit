package cz.cartkit.shared.update

enum class UpdateSource { WEB, GITHUB }

class UpdateUrls(private val webBase: String, repo: String) {
    private val webHost = webBase.removePrefix("https://").substringBefore('/')
    private val downloadPath = repo.removePrefix("https://github.com") + "/releases/download/"
    val webManifest = "$webBase/latest.json"
    val githubManifest = "$repo/releases/latest/download/latest.json"

    fun allowsPage(url: String) = url == webBase

    fun allowsApk(url: String): Boolean {
        if (safeHost(url) != "github.com") return false
        val path = url.substringBefore('?').removePrefix("https://").substringAfter('/', "")
        return ("/$path").startsWith(downloadPath) && path.lastOrNull() != '/'
    }

    fun allowsRedirect(source: UpdateSource, url: String): Boolean = when (source) {
        UpdateSource.WEB -> safeHost(url) == webHost
        UpdateSource.GITHUB -> safeHost(url) in githubHosts
    }

    private companion object {
        val githubHosts = setOf("github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com")
        val hex = "0123456789abcdefABCDEF"
        val encodedBoundary = Regex("%(?:2f|5c|25|3f|23)", RegexOption.IGNORE_CASE)
        val encodedDot = Regex("%2e", RegexOption.IGNORE_CASE)

        // Kontrola původního zápisu před normalizací klientem nebo prohlížečem.
        fun safeHost(url: String): String? {
            if (url.length > 4096 || !url.startsWith("https://")) return null
            if (url.any { it !in '!'..'~' || it in "\\#<>\"^`{|}[]" }) return null
            for (i in url.indices) {
                if (url[i] == '%' && (i + 2 >= url.length || url[i + 1] !in hex || url[i + 2] !in hex)) return null
            }
            val location = url.substringBefore('?').removePrefix("https://")
            val path = location.substringAfter('/', "")
            if (encodedBoundary.containsMatchIn(path)) return null
            if (encodedDot.replace(path, ".").split('/').any { it == "." || it == ".." }) return null
            return location.substringBefore('/').removeSuffix(":443")
        }
    }
}
