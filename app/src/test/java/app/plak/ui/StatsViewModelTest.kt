package app.plak.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class StatsViewModelTest {
    @Test
    fun `listening time rounds to whole minutes`() {
        assertEquals(0L to 0L, listeningHoursMinutes(0))
        assertEquals(0L to 0L, listeningHoursMinutes(29))
        assertEquals(0L to 1L, listeningHoursMinutes(30))
        assertEquals(1L to 0L, listeningHoursMinutes(3600))
        assertEquals(2L to 5L, listeningHoursMinutes(2 * 3600 + 5 * 60 + 20))
    }
}
