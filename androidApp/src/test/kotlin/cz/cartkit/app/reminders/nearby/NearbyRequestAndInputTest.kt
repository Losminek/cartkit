package cz.cartkit.app.reminders.nearby

import cz.cartkit.shared.reminder.Coordinates
import cz.cartkit.shared.reminder.parseCoordinates
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.testng.annotations.Test

class NearbyRequestAndInputTest {
    @Test fun highAccuracyRequestStartsAtApi31() {
        assertFalse(supportsHighAccuracyRequest(29))
        assertFalse(supportsHighAccuracyRequest(30))
        assertTrue(supportsHighAccuracyRequest(31))
        assertTrue(supportsHighAccuracyRequest(36))
    }

    @Test fun prefilledCoordinatesNearZeroCanBeSavedWithoutEditing() {
        val input = formatCoordinateInput(0.0001, -0.00002)
        assertEquals("0.00010, -0.00002", input)
        assertEquals(Coordinates(0.0001, -0.00002), parseCoordinates(input))
    }
}
