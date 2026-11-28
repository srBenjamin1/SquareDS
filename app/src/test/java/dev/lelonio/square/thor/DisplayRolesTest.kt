package dev.lelonio.square.thor

import dev.lelonio.square.thor.display.*
import org.junit.Assert.*
import org.junit.Test

class DisplayRolesTest {
    private fun screen(id: Int, name: String = "panel-$id", on: Boolean = true, presentation: Boolean = false,
        width: Int = 1920, height: Int = 1080, density: Int = 320) =
        ThorDisplayInfo(id, name, if (on) 2 else 1, if (presentation) 8 else 0, width, height, density)

    @Test fun singleScreenKeepsTheBrowserInTheMainInterface() {
        val pair = DisplayRoles.resolve(listOf(screen(0)))
        assertEquals(0, pair.primaryId)
        assertNull(pair.secondaryId)
    }
    @Test fun systemSleepIsDistinguishedFromDisconnection() {
        assertTrue(DisplayRoles.resolve(listOf(screen(0, on = false), screen(4, on = false))).isSleeping)
        assertFalse(DisplayRoles.resolve(emptyList()).isSleeping)
        assertFalse(DisplayRoles.resolve(listOf(screen(0), screen(4, on = false))).isSleeping)
        assertFalse(DisplayRoles.resolve(listOf(screen(0), screen(4))).isSleeping)
    }
    @Test fun discoveryDoesNotAssumeASecondaryIdOrManufacturer() {
        for (id in listOf(1, 2, 4, 12)) {
            val pair = DisplayRoles.resolve(listOf(screen(0), screen(id)))
            assertEquals(id, pair.secondaryId)
        }
    }
    @Test fun presentationCapabilityIsPreferredOverEnumerationOrder() {
        assertEquals(9, DisplayRoles.resolve(listOf(screen(5), screen(9, presentation = true), screen(0))).secondaryId)
    }
    @Test fun manualRolesCanBeSwapped() {
        val pair = DisplayRoles.resolve(listOf(screen(0), screen(2)), DisplaySelection(2), DisplaySelection(0))
        assertEquals(2, pair.primaryId)
        assertEquals(0, pair.secondaryId)
    }
    @Test fun disconnectAndPowerOffRecoverSingleScreenAndReconnectRecoversRoles() {
        val external = screen(2, "external")
        val selected = DisplaySelection(2, external.signature)
        assertNull(DisplayRoles.resolve(listOf(screen(0)), browserSelection = selected).secondaryId)
        assertNull(DisplayRoles.resolve(listOf(screen(0), external.copy(state = 1)), browserSelection = selected).secondaryId)
        assertEquals(7, DisplayRoles.resolve(listOf(screen(0), external.copy(id = 7)), browserSelection = selected).secondaryId)
    }
    @Test fun reusedIdDoesNotOverrideSavedIdentity() {
        val desired = screen(2, "desired")
        val pair = DisplayRoles.resolve(listOf(screen(0), screen(2, "other"), desired.copy(id = 9)),
            browserSelection = DisplaySelection(2, desired.signature))
        assertEquals(9, pair.secondaryId)
    }
    @Test fun rotationAndDensityDoNotChangeRoles() {
        val original = screen(4)
        val rotated = original.copy(width = 1080, height = 1920, densityDpi = 480)
        assertEquals(original.signature, rotated.signature)
        assertEquals(4, DisplayRoles.resolve(listOf(screen(0), rotated),
            browserSelection = DisplaySelection(4, original.signature)).secondaryId)
    }
    @Test fun collidingOrInvalidPreferencesStillProduceDistinctRoles() {
        val screens = listOf(screen(0), screen(1))
        for (bad in listOf(0, 1, 999)) {
            val pair = DisplayRoles.resolve(screens, DisplaySelection(bad), DisplaySelection(bad))
            assertNotEquals(pair.primaryId, pair.secondaryId)
        }
        assertEquals(6, DisplayRoles.resolve(listOf(screen(0, on = false), screen(6))).primaryId)
    }
}
