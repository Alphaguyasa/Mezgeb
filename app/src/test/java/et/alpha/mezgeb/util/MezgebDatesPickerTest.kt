package et.alpha.mezgeb.util

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/** A Material date picker speaks midnight UTC; the shop's day is a local one. */
class MezgebDatesPickerTest {

    private val addis: ZoneId = ZoneId.of("Africa/Addis_Ababa")

    private fun local(text: String): Long =
        LocalDateTime.parse(text).atZone(addis).toInstant().toEpochMilli()

    private fun picked(text: String): Long =
        LocalDate.parse(text).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

    @Test
    fun `an entry made after midnight opens the picker on its own day`() {
        assertEquals(picked("2027-01-01"), MezgebDates.toPickerDay(local("2027-01-01T01:30"), addis))
        assertEquals(picked("2027-01-01"), MezgebDates.toPickerDay(local("2027-01-01T21:00"), addis))
    }

    @Test
    fun `confirming the picker without a change moves nothing`() {
        for (time in listOf("2027-01-01T00:00", "2027-01-01T01:30", "2027-01-01T23:59")) {
            val at = local(time)
            assertEquals(at, MezgebDates.withPickedDay(at, MezgebDates.toPickerDay(at, addis), addis))
        }
    }

    @Test
    fun `a picked day keeps the time of day`() {
        assertEquals(
            local("2026-12-24T01:30"),
            MezgebDates.withPickedDay(local("2027-01-01T01:30"), picked("2026-12-24"), addis),
        )
    }
}
