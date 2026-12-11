package cz.cartkit.shared.backup

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull

class CustomerNumberBackupTest {
    // Frozen card schema and data.json from the 1.0.1 format.
    @Serializable
    private data class LegacyCard(
        val id: String, val createdAt: Long, val updatedAt: Long, val deletedAt: Long?, val rev: Long,
        val storeId: String, val number: String, val barcodeFormat: String, val barcodeValue: String,
        val note: String?, val frontPhotoPath: String?, val backPhotoPath: String?, val lastUsedAt: Long?,
        val validUntil: String?, val favorite: Boolean, val position: Long, val barcodeEncoding: String?,
        val tileStyle: String, val customImagePath: String?,
    )

    private val legacy = """
        {"stores":[{"id":"00000000-0000-4000-8000-000000000001","createdAt":1,"updatedAt":1,"deletedAt":null,
        "rev":1,"name":"Sad","chainId":null,"colorArgb":42,"position":0,"favorite":false,"latitude":null,"longitude":null}],
        "cards":[{"id":"00000000-0000-4000-8000-000000000002","createdAt":1,"updatedAt":1,"deletedAt":null,
        "rev":1,"storeId":"00000000-0000-4000-8000-000000000001","number":"001","barcodeFormat":"NONE","barcodeValue":"001",
        "note":null,"frontPhotoPath":null,"backPhotoPath":null,"lastUsedAt":null,"validUntil":null,"favorite":false,
        "position":0,"barcodeEncoding":null,"tileStyle":"AUTO","customImagePath":null}],"lists":[],"items":[]}
    """.trimIndent()

    private fun cardJson(json: String) = Json.parseToJsonElement(json).jsonObject.getValue("cards").jsonArray.single().toString()

    @Test fun oldDataLoadsAndEmptyNumberRemainsReadableByLegacyDecoder() {
        val snapshot = decodeSnapshot(legacy)
        assertNull(snapshot.cards.single().customerNumber)
        val expected = Json.decodeFromString<LegacyCard>(cardJson(legacy))
        for (json in listOf(snapshot.encode(), buildString { snapshot.writeJson { append(it) } })) {
            assertFalse("\"customerNumber\"" in json)
            assertEquals(expected, Json.decodeFromString<LegacyCard>(cardJson(json)))
            assertEquals(snapshot, decodeSnapshot(json))
        }
    }

    @Test fun blankOrPaddedImportedNumberIsNormalized() {
        val blank = decodeSnapshot(legacy.replace("\"customImagePath\":null}", "\"customImagePath\":null,\"customerNumber\":\"   \"}"))
        assertNull(blank.cards.single().customerNumber)
        assertFalse("\"customerNumber\"" in blank.encode())
        val padded = decodeSnapshot(legacy.replace("\"customImagePath\":null}", "\"customImagePath\":null,\"customerNumber\":\" C-7 \"}"))
        assertEquals("C-7", padded.cards.single().customerNumber)
    }

    @Test fun filledNumberRoundTripsAndIsAnUnknownKeyForLegacyDecoder() {
        val before = decodeSnapshot(legacy)
        val card = before.cards.single().copy(customerNumber = "C-002", rev = 2, updatedAt = 2)
        val changed = before.copy(cards = listOf(card))
        for (json in listOf(changed.encode(), buildString { changed.writeJson { append(it) } })) {
            assertEquals(changed, decodeSnapshot(json))
            assertFailsWith<SerializationException> { Json.decodeFromString<LegacyCard>(cardJson(json)) }
        }
        assertEquals(card, planRestore(before, changed, false, 3).after.cards.single())
        assertNull(changed.copy(cards = listOf(card.copy(deletedAt = 2))).redactTombstones(3).cards.single().customerNumber)
    }
}
