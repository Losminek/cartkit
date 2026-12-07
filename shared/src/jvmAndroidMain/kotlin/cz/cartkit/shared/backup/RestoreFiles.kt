package cz.cartkit.shared.backup

import cz.cartkit.shared.ShoppingRepository
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.uuid.Uuid

/** Caller serializes all local media writers, including startup recovery and logo publication. */
class RestoreFiles(private val root: File, private val repo: ShoppingRepository) {
    private val groups = listOf("cards", "items", "logos")
    private val journal = root.resolve(".restore")
    private fun move(from: File, to: File) { Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE) }

    fun recover() {
        if (!journal.exists()) return
        val ready = journal.resolve("ready")
        if (ready.exists() && !repo.generationIsCommitted(ready.readText())) {
            for (group in groups) {
                val staged = journal.resolve("next/$group")
                val old = journal.resolve("old/$group")
                val live = root.resolve(group)
                if (!staged.exists() && live.exists()) move(live, staged)
                if (old.exists()) move(old, live)
            }
        }
        // Once ready is removed, an interrupted cleanup cannot roll the directories back twice.
        Files.deleteIfExists(ready.toPath())
        check(journal.deleteRecursively())
    }

    fun apply(plan: RestorePlan, imported: ImportedData, replace: Boolean, logos: Boolean,
              afterSwitch: () -> Unit = {}): Boolean {
        recover()
        val token = Uuid.random().toString()
        val localKeys = photoKeys(plan.before, root)
        val remoteKeys = photoKeys(imported.snapshot, root)
        val useRemote = if (replace) remoteKeys else {
            // Immutable filenames can occur on both sides. A full record tie retains local bytes.
            val beforeCards = plan.before.cards.associateBy { it.id }
            val beforeItems = plan.before.items.associateBy { it.id }
            photoKeys(plan.after.copy(cards = plan.after.cards.filter { beforeCards[it.id] != it },
                items = plan.after.items.filter { beforeItems[it.id] != it }), root).intersect(remoteKeys)
        }
        val next = journal.resolve("next")
        val restoredLogos = mutableListOf<String>()
        check(journal.mkdirs())
        var committed = false
        try {
            groups.forEach { check(next.resolve(it).mkdirs()) }
            check(journal.resolve("old").mkdir())
            fun stage(key: String, source: File) {
                val target = next.resolve(key)
                Files.createDirectories(target.toPath().parent)
                Files.copy(source.toPath(), target.toPath())
            }
            for (key in photoKeys(plan.after, root)) {
                val source = if (key in useRemote || key !in localKeys) imported.files.getValue(key) else root.resolve(key)
                stage(key, source)
            }
            if (logos) for (chain in knownChains) {
                val key = logoKey(chain)
                val existing = root.resolve(key).takeIf { !replace && it.isFile }
                (existing ?: imported.files[key])?.let {
                    stage(key, it)
                    if (existing == null) restoredLogos += chain
                }
            }
            journal.resolve("token").writeText(token)
            move(journal.resolve("token"), journal.resolve("ready"))
            repo.restore(plan, token, replace) {
                if (replace || !logos) repo.clearLogoPaths()
                for (chain in restoredLogos) repo.restoredLogo(chain, logoKey(chain))
                for (group in groups) {
                    val live = root.resolve(group)
                    if (live.exists()) move(live, journal.resolve("old/$group"))
                    move(next.resolve(group), live)
                }
                afterSwitch()
            }
            committed = true
        } finally { if (!committed) recover() }
        // A cleanup error after COMMIT must not invite the user to import the same cards twice.
        return try { recover(); true } catch (_: Exception) { false }
    }
}
