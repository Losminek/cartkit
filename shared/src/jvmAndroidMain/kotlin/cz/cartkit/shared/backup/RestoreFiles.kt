package cz.cartkit.shared.backup

import cz.cartkit.shared.ShoppingRepository
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.uuid.Uuid

/** Caller serializes all local media writers, including startup recovery. */
class RestoreFiles(private val root: File, private val repo: ShoppingRepository) {
    private val groups = listOf("cards", "items")
    private val journal = root.resolve(".restore")
    private fun move(from: File, to: File) { Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE) }

    fun recover() {
        if (!journal.exists()) return
        val ready = journal.resolve("ready")
        if (ready.exists() && !repo.generationIsCommitted(ready.readText())) {
            // An interrupted pre-1.0.2 restore can still contain the former logo directory.
            val legacy = journal.resolve("next/logos").exists() || journal.resolve("old/logos").exists()
            for (group in if (legacy) groups + "logos" else groups) {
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

    fun apply(plan: RestorePlan, imported: ImportedData, replace: Boolean,
              afterSwitch: () -> Unit = {}): Boolean {
        recover()
        val token = Uuid.random().toString()
        val localPhotos = photoPairs(plan.before, root)
        val remotePhotos = photoPairs(imported.snapshot, root)
        val useRemote = if (replace) remotePhotos else {
            // A newer use time alone does not select incoming card photos.
            val beforeCards = plan.before.cards.associateBy { it.id }
            val beforeItems = plan.before.items.associateBy { it.id }
            photoPairs(plan.after.copy(cards = plan.after.cards.filter { beforeCards[it.id]?.sameContentAs(it) != true },
                items = plan.after.items.filter { beforeItems[it.id] != it }), root).intersect(remotePhotos)
        }
        val next = journal.resolve("next")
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
            for (photo in photoPairs(plan.after, root)) {
                val main = root.resolve(photo.path)
                val thumb = root.resolve(photo.thumb)
                // Membership also checks the winning item's hash against the verified input.
                val fromBackup = photo in useRemote || photo !in localPhotos ||
                    (photo in remotePhotos && (!main.isFile || !thumb.isFile))
                if (fromBackup) {
                    stage(photo.path, imported.files.getValue(photo.path))
                    stage(photo.thumb, imported.files.getValue(photo.thumb))
                } else {
                    stage(photo.path, main)
                    stage(photo.thumb, thumb)
                }
            }
            journal.resolve("token").writeText(token)
            move(journal.resolve("token"), journal.resolve("ready"))
            repo.restore(plan, token, replace) {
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
