package cz.cartkit.shared.reminder

import cz.cartkit.shared.model.Store
import kotlin.math.*
import kotlin.uuid.Uuid

data class Coordinates(val latitude: Double, val longitude: Double) {
    val valid get() = latitude in -90.0..90.0 && longitude in -180.0..180.0
    fun rounded() = Coordinates(round(latitude * 100_000) / 100_000, round(longitude * 100_000) / 100_000)
}

private val decimal = """[+-]?[0-9]+(?:\.[0-9]+)?"""
private val commaSeparated = Regex("""($decimal)\s*,\s*($decimal)""")
private val localDecimal = """[+-]?[0-9]+(?:[.,][0-9]+)?"""
private val spaceSeparated = Regex("""($localDecimal)\s+($localDecimal)""")

fun parseCoordinates(text: String): Coordinates? {
    val input = text.trim()
    val match = spaceSeparated.matchEntire(input) ?: commaSeparated.matchEntire(input) ?: return null
    val (lat, lon) = match.destructured
    return Coordinates(lat.replace(',', '.').toDouble(), lon.replace(',', '.').toDouble())
        .takeIf { it.valid }?.rounded()
}

private const val RADIANS = PI / 180.0
private const val EARTH_RADIUS_M = 6_371_000.0

fun distanceMeters(a: Coordinates, b: Coordinates): Double {
    val latitude = sin((b.latitude - a.latitude) * RADIANS / 2)
    val longitude = sin((b.longitude - a.longitude) * RADIANS / 2)
    val h = latitude * latitude + cos(a.latitude * RADIANS) * cos(b.latitude * RADIANS) * longitude * longitude
    return 2 * EARTH_RADIUS_M * asin(sqrt(h.coerceIn(0.0, 1.0)))
}

fun nearbyStore(stores: List<Store>, lat: Double, lon: Double, accuracyM: Double): Store? {
    val here = Coordinates(lat, lon)
    if (!here.valid || accuracyM !in 0.0..500.0) return null
    val limit = 150.0 + min(accuracyM, 100.0)
    return stores.asSequence().filter { it.deletedAt == null }.mapNotNull { store ->
        val point = Coordinates(store.latitude ?: return@mapNotNull null, store.longitude ?: return@mapNotNull null)
        if (!point.valid) return@mapNotNull null
        val distance = distanceMeters(here, point)
        if (distance <= limit) store to distance else null
    }.minWithOrNull(compareBy<Pair<Store, Double>> { it.second }.thenBy { it.first.position }.thenBy { it.first.id })?.first
}

data class NearbyCandidate(val store: Store, val hasList: Boolean, val listId: Uuid?, val cardId: Uuid?)

fun nearbyCandidate(targets: ReminderTargets): NearbyCandidate? {
    val (store, lists, counts, cards) = targets
    if (store.deletedAt != null) return null
    val notice = reminderNotice(store, lists, counts, cards)
    val card = notice?.cardId ?: preferredCard(store, cards)?.id
    if (notice == null && card == null) return null
    return NearbyCandidate(store, notice != null, notice?.listId, card)
}
