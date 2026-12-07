package cz.cartkit.shared.reminder

import cz.cartkit.shared.ListKind
import cz.cartkit.shared.list.ListDb
import kotlin.test.*
import kotlin.uuid.Uuid
import org.testng.annotations.Test

class NearbyStoreTest : ListDb() {
    private val here = Coordinates(50.08123, 14.41234)

    @Test fun distanceAndAccuracyBoundaries() {
        val north = Coordinates(here.latitude + 0.01, here.longitude)
        assertEquals(1112.0, distanceMeters(here, north), 1.0)
        val store = repo.createStore("U dubu", 42).copy(latitude = here.latitude + 0.0018, longitude = here.longitude)
        val distance = distanceMeters(here, Coordinates(requireNotNull(store.latitude), here.longitude))
        fun select(accuracy: Double) = nearbyStore(listOf(store), here.latitude, here.longitude, accuracy)
        assertEquals(store, select(distance - 150))
        assertNull(select(distance - 150.01))
        assertEquals(store, select(500.0))
        assertNull(select(600.0))
        assertNull(select(Double.NaN))
        val far = store.copy(latitude = here.latitude + 0.0023) // over 250 m
        assertNull(nearbyStore(listOf(far), here.latitude, here.longitude, 500.0))
    }

    @Test fun nearestEligibleStoreThenPositionThenUuid() {
        val a = repo.createStore("U dubu", 42).copy(latitude = here.latitude, longitude = here.longitude,
            id = Uuid.parse("00000000-0000-4000-8000-000000000001"), position = 1)
        val b = a.copy(id = Uuid.parse("00000000-0000-4000-8000-000000000002"))
        val far = b.copy(id = Uuid.random(), latitude = here.latitude + 0.0005, position = 0)
        val ignored = listOf(a.copy(position = 0, deletedAt = 1), a.copy(position = 0, latitude = null))
        assertNull(nearbyStore(ignored, here.latitude, here.longitude, 0.0))
        assertEquals(a, nearbyStore(ignored + listOf(far, b.copy(position = 2), a), here.latitude, here.longitude, 0.0))
        assertEquals(a, nearbyStore(listOf(b, a), here.latitude, here.longitude, 0.0))
    }

    @Test fun coordinatesAcceptBothDecimalConventionsAndRoundAfterValidation() {
        val point = Coordinates(50.0875, 14.4213)
        assertEquals(point, parseCoordinates("50.0875, 14.4213"))
        assertEquals(point, parseCoordinates("50,0875 14,4213"))
        assertEquals(Coordinates(-50.08751, 14.42130), parseCoordinates("-50.087506, 14.421304"))
        for (invalid in listOf("", "NaN, 0", "0, Infinity", "-90.000001, 0", "0, 181", "50 14 2", "50,14,2")) {
            assertNull(parseCoordinates(invalid), invalid)
        }
    }

    @Test fun bannerActionsComeFromActiveCardOrPendingStoreLists() {
        val store = repo.createStore("U dubu", 42)
        val list = repo.createShoppingList("Víkend", ListKind.STORE, store.id)
        val card = repo.createCard(store.id, "1", "NONE", "1")
        val empty = ReminderTargets(store, listOf(list), mapOf(list.id to 0L), emptyList())
        assertNull(nearbyCandidate(empty))
        assertNull(nearbyCandidate(empty.copy(cards = listOf(card.copy(deletedAt = 1)))))
        assertEquals(NearbyCandidate(store, false, null, card.id), nearbyCandidate(empty.copy(cards = listOf(card))))
        val pending = empty.copy(counts = mapOf(list.id to 1L))
        assertEquals(NearbyCandidate(store, true, list.id, null), nearbyCandidate(pending))
        val second = list.copy(id = Uuid.random())
        assertEquals(NearbyCandidate(store, true, null, card.id), nearbyCandidate(pending.copy(
            lists = listOf(list, second), counts = mapOf(list.id to 1L, second.id to 1L), cards = listOf(card))))
    }
}
