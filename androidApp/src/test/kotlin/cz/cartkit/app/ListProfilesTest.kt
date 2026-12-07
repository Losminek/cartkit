package cz.cartkit.app

import cz.cartkit.app.backup.exportMessage
import cz.cartkit.app.media.PhotoProfile
import cz.cartkit.app.lists.localListDay
import java.time.Instant
import java.time.ZoneId
import cz.cartkit.shared.backup.ExportIssue
import kotlin.test.assertEquals
import org.testng.annotations.Test

class ListProfilesTest {
    @Test fun dayDefaultAtLocalMidnight() {
        val instant = Instant.parse("2026-12-04T23:00:00Z")
        val zone = ZoneId.of("Europe/Prague")
        assertEquals("2026-12-05", localListDay(instant, zone))
        assertEquals("2026-12-04", localListDay(instant.minusMillis(1), zone))
    }

    @Test fun itemAndCardEncodingProfiles() {
        with(PhotoProfile.ITEM) {
            assertEquals(80, quality)
            assertEquals(1600, edge)
            assertEquals(256, thumbEdge)
            assertEquals(50_000L, thumbBytes)
        }
        with(PhotoProfile.CARD) {
            assertEquals(90, quality)
            assertEquals(1600, edge)
            assertEquals(512, thumbEdge)
        }
    }

    @Test fun eachExportFailureHasItsOwnMessage() {
        val expected = mapOf(
            ExportIssue.ENTRY_COUNT to R.string.export_too_many_files,
            ExportIssue.PHOTO_SIZE to R.string.export_photo_size,
            ExportIssue.ARCHIVE_SIZE to R.string.export_archive_size,
            ExportIssue.DATA_SIZE to R.string.export_data_size,
            ExportIssue.ENTITY_COUNT to R.string.export_entity_count,
            ExportIssue.MISSING_ITEM_PHOTO to R.string.export_missing_item_photo,
        )
        assertEquals(expected, ExportIssue.entries.associateWith(::exportMessage))
        assertEquals(expected.size, expected.values.toSet().size)
    }
}
