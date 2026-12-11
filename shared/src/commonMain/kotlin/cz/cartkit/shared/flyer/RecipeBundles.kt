@file:OptIn(kotlin.time.ExperimentalTime::class)

package cz.cartkit.shared.flyer

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/** Všechny čtečky a zapisovače stejného úložiště sdílejí jednu transakční hranici. */
interface RecipeStorage {
    fun <T> locked(action: RecipeTransaction.() -> T): T
}

enum class ReceiptScan { COMPLETE, DAMAGED_RECEIPT, INCOMPLETE }
data class StoredBoundary(val highest: ReleaseBoundary?, val needsRepair: Boolean = false,
                          val scan: ReceiptScan = ReceiptScan.COMPLETE)

interface RecipeTransaction {
    fun boundary(): StoredBoundary
    fun envelope(): Envelope?
    fun files(): Map<String, ByteArray>
    /** Při výjimce zůstane čitelná celá předchozí generace včetně hranice. */
    fun activate(bytes: BundleBytes, boundary: ReleaseBoundary): List<BundleError>
    fun discardGenerations(floor: ReleaseBoundary)
    fun repairBoundary(boundary: ReleaseBoundary, verifiedActive: ReleaseBoundary?)
}

enum class RecipeOrigin { APK, DOWNLOADED }
data class ActiveRecipes(
    val content: RecipeSet, val release: ReleaseBoundary, val origin: RecipeOrigin,
    val accepted: ReleaseBoundary, val stale: Boolean, val diagnostics: List<BundleError>
)
sealed interface ManifestPlan {
    data object Current : ManifestPlan
    data class NeedFiles(val files: List<BundleFile>) : ManifestPlan
}

class RecipeBundles(
    private val verifier: BundleVerifier, private val storage: RecipeStorage,
    private val bundled: BundledRecipeSource, private val now: () -> Instant = { Clock.System.now() }
) {
    private data class Edition(val set: RecipeSet, val release: ReleaseBoundary, val files: Map<String, ByteArray>)
    private val apk by lazy {
        val bytes = bundled.read()
        val header = verifier.header(bytes.envelope, apk = true)
        Edition(verifier.contents(header.files(), bytes.files, header.schema), header.release, bytes.files)
    }
    val bundledContent: RecipeSet get() = apk.set
    private val lastActivation = MutableStateFlow<ReleaseBoundary?>(null)
    val activations = lastActivation.asStateFlow()

    private var lastEquivocation = false // Přístup jen pod zámkem storage.

    private fun RecipeTransaction.load(forUpdate: Boolean = false, onFiles: (Map<String, ByteArray>) -> Unit = {}): ActiveRecipes {
        val notes = mutableListOf<BundleError>()
        fun <T> recover(read: () -> T): T? = when (val result = checked(read)) {
            is BundleResult.Ok -> result.value
            is BundleResult.Rejected -> { notes += result.reason; null }
        }
        val checkpoint = recover { boundary() }
        val complete = checkpoint != null && checkpoint.scan != ReceiptScan.INCOMPLETE
        if (forUpdate) need(complete, BundleError.STORAGE)
        if (checkpoint != null && checkpoint.scan != ReceiptScan.COMPLETE) notes += BundleError.STORAGE
        val floor = checkpoint?.highest
        var highest = floor?.takeIf { it.sequence > apk.release.sequence } ?: apk.release
        val stored = recover {
            envelope()?.let {
                val header = verifier.header(it)
                if (header.release.sequence <= apk.release.sequence) {
                    if (header.release.sequence == apk.release.sequence && header.release.manifestSha256 != apk.release.manifestSha256)
                        notes += BundleError.EQUIVOCATION
                    if (complete) discardGenerations(highest)
                    return@let null
                }
                need(header.release.sequence >= highest.sequence, BundleError.OLDER)
                if (header.release.sequence == highest.sequence)
                    need(header.release.manifestSha256 == highest.manifestSha256, BundleError.EQUIVOCATION)
                val files = files()
                Edition(verifier.contents(header.files(), files, header.schema), header.release, files)
            }
        }
        if (stored != null && stored.release.sequence >= highest.sequence) highest = stored.release
        val shouldRepair = checkpoint?.needsRepair == true ||
            (highest != floor && (floor != null || stored != null || notes.isNotEmpty()))
        if (complete && shouldRepair) {
            val repaired = recover { repairBoundary(highest, stored?.release) }
            if (forUpdate) need(repaired != null, BundleError.STORAGE)
        }
        if (lastEquivocation) notes += BundleError.EQUIVOCATION
        val active = stored ?: apk
        onFiles(active.files)
        return ActiveRecipes(active.set, active.release, if (stored == null) RecipeOrigin.APK else RecipeOrigin.DOWNLOADED,
            highest, now() - issuedInstant(active.release.issuedAt) > STALE_DAYS.days, notes)
    }

    fun state(): BundleResult<ActiveRecipes> {
        val result = checked { storage.locked { load() } }
        if (result != BundleResult.Rejected(BundleError.STORAGE)) return result
        // Například zámek na nečitelném disku. Aktualizace stále vyžaduje transakci.
        return checked {
            ActiveRecipes(apk.set, apk.release, RecipeOrigin.APK, apk.release,
                now() - issuedInstant(apk.release.issuedAt) > STALE_DAYS.days, listOf(BundleError.STORAGE))
        }
    }

    private fun plan(header: VerifiedHeader, state: ActiveRecipes): ManifestPlan = try {
        header.plan(apk.release.sequence, state.accepted, state.release)
    } catch (e: BundleException) {
        if (e.reason == BundleError.EQUIVOCATION) lastEquivocation = true
        throw e
    }

    fun inspect(envelope: Envelope): BundleResult<ManifestPlan> = checked {
        val header = verifier.header(envelope.snapshot())
        storage.locked {
            val result = plan(header, load(forUpdate = true))
            need(envelope.tag == null || envelope.tag == header.release.sequence, BundleError.VALIDATION)
            result
        }
    }

    fun activate(bytes: BundleBytes): BundleResult<ActiveRecipes> = checked {
        val envelope = bytes.envelope.snapshot()
        val header = verifier.header(envelope)
        storage.locked {
            val current = load(forUpdate = true)
            when (val plan = plan(header, current)) {
                ManifestPlan.Current -> current
                is ManifestPlan.NeedFiles -> {
                    val budget = BundleBudget()
                    val files = bytes.files.mapValues { (path, data) ->
                        budget.add(path, data.size.toLong())
                        data.copyOf()
                    }
                    val set = verifier.contents(plan.files, files, header.schema)
                    val release = header.release
                    val result = ActiveRecipes(set, release, RecipeOrigin.DOWNLOADED, release,
                        now() - issuedInstant(release.issuedAt) > STALE_DAYS.days, emptyList())
                    val diagnostics = activate(BundleBytes(envelope, files), release)
                    lastEquivocation = false
                    lastActivation.value = release
                    result.copy(diagnostics = diagnostics)
                }
            }
        }
    }

    suspend fun update(source: RecipeUpdateSource): BundleResult<ActiveRecipes> {
        try {
            currentCoroutineContext().ensureActive()
            val envelope = source.envelope()?.snapshot() ?: return state()
            val header = verifier.header(envelope)
            val reused = mutableMapOf<String, ByteArray>()
            val plan = storage.locked {
                var previous = emptyMap<String, ByteArray>()
                val state = load(forUpdate = true) { previous = it }
                val next = plan(header, state)
                need(envelope.tag == null || envelope.tag == header.release.sequence, BundleError.VALIDATION)
                if (next is ManifestPlan.NeedFiles) for (file in next.files) {
                    val bytes = previous[file.path] ?: continue
                    if (bytes.size == file.size && verifier.crypto.sha256(bytes).toHexString() == file.sha256)
                        reused[file.path] = bytes
                }
                next
            }
            if (plan == ManifestPlan.Current) return state()
            val files = (plan as ManifestPlan.NeedFiles).files.associate { file ->
                currentCoroutineContext().ensureActive()
                val data = reused[file.path] ?: source.file(file.path, file.size)
                need(data.size <= fileLimit(file.path), BundleError.LIMIT)
                need(data.size == file.size, BundleError.COMPLETENESS)
                file.path to data.copyOf()
            }
            // Znovu porovná hranici uvnitř transakce, jiná aktualizace mohla mezitím uspět.
            currentCoroutineContext().ensureActive()
            return activate(BundleBytes(envelope, files))
        } catch (e: CancellationException) {
            throw e
        } catch (e: BundleException) {
            return BundleResult.Rejected(e.reason)
        } catch (_: Exception) {
            return BundleResult.Rejected(BundleError.STORAGE)
        }
    }
}

internal fun Envelope.snapshot(): Envelope {
    need(manifest.size <= MANIFEST_BYTES && signature.size == SIGNATURE_BYTES, BundleError.LIMIT)
    return Envelope(manifest.copyOf(), signature.copyOf(), tag)
}
