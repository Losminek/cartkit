// Run against the same production parser as UpdateInfoTest.
import cz.cartkit.shared.update.UpdateUrls
import cz.cartkit.shared.update.parseUpdate
import java.io.File

fun main(args: Array<String>) {
    val urls = UpdateUrls("https://www.daniel.losak.cz/cartkit", "https://github.com/Losminek/cartkit")
    val files = File(args.single()).listFiles()!!.filter { it.name.startsWith("latest-") && it.extension == "json" }
    require(files.any { it.name == "latest-valid.json" })
    for (file in files.sortedBy { it.name }) {
        val accepted = parseUpdate(file.readBytes(), urls) != null
        check(accepted == (file.name in setOf("latest-valid.json", "latest-invalid-notes-en-missing.json"))) { file.name }
        println("${file.name} ${if (accepted) "accepted" else "rejected"}")
    }
}
