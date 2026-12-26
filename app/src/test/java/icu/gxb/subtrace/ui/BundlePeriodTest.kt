package icu.gxb.subtrace.ui

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class BundlePeriodTest {
    private fun day(date: String) = LocalDate.parse(date).toEpochDay()

    @Test fun shiftsCalendarTermsAndExactDayDurationsFromEachMembersOwnDate() {
        assertEquals(day("2028-02-29"), nextBundleEnd(day("2027-05-01"), day("2027-06-01"), day("2028-01-31")))
        assertEquals(day("2027-03-31"), nextBundleEnd(day("2027-01-31"), day("2027-02-28"), day("2027-02-28")))
        assertEquals(day("2027-08-30"), nextBundleEnd(day("2027-01-12"), day("2027-04-12"), day("2027-05-30")))
        assertEquals(day("2027-03-05"), nextBundleEnd(day("2027-01-01"), day("2027-01-08"), day("2027-02-26")))
    }
}
