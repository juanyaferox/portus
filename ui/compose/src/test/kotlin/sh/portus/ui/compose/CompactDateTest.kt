package sh.portus.ui.compose

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import sh.portus.ui.compose.common.formatCompactDate
import sh.portus.ui.compose.common.formatRelativeLastConnected
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.TimeZone
import sh.portus.ui.compose.common.formatSpokenDate

class CompactDateTest {
    private val previousZone = TimeZone.getDefault()

    @Before
    fun setUp() = TimeZone.setDefault(TimeZone.getTimeZone("Europe/Madrid"))

    @After
    fun tearDown() = TimeZone.setDefault(previousZone)

    private fun at(text: String) = LocalDateTime.parse(text).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val now = at("2026-12-23T10:00:00")

    @Test
    fun aRowTellsTheHourTodayAndTheDayBefore() {
        assertEquals("08:15", formatCompactDate(at("2026-12-23T08:15:00"), now))
        assertEquals("ayer", formatCompactDate(at("2026-12-22T23:50:00"), now))
        assertEquals("ayer", formatCompactDate(at("2026-12-22T00:05:00"), now))
    }

    @Test
    fun theDayBeforeYesterdayIsNotYesterday() {
        assertEquals("21.12", formatCompactDate(at("2026-12-21T22:00:00"), now))
        assertEquals("21.12", formatRelativeLastConnected(at("2026-12-21T22:00:00"), now))
    }

    @Test
    fun anotherYearIsTold() {
        assertEquals("03.01", formatCompactDate(at("2026-01-03T12:00:00"), now))
        assertEquals("03.12.19", formatCompactDate(at("2019-12-03T12:00:00"), now))
        assertEquals("03.12.19", formatRelativeLastConnected(at("2019-12-03T12:00:00"), now))
    }

    @Test
    fun aDateIsSaidInWords() {
        assertEquals("hoy a las 08:15", formatSpokenDate(at("2026-12-23T08:15:00"), now))
        assertEquals("ayer", formatSpokenDate(at("2026-12-22T00:05:00"), now))
        assertEquals("3 de enero", formatSpokenDate(at("2026-01-03T12:00:00"), now))
        assertEquals("3 de diciembre de 2019", formatSpokenDate(at("2019-12-03T12:00:00"), now))
    }

    @Test
    fun changingTheTimeZoneOfThePhoneChangesTheHour() {
        val noon = at("2026-12-23T09:00:00")
        assertEquals("09:00", formatCompactDate(noon, now))
        TimeZone.setDefault(TimeZone.getTimeZone("Atlantic/Canary"))
        assertEquals("08:00", formatCompactDate(noon, now))
    }
}
