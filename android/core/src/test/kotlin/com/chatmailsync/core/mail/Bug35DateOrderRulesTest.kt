package com.chatmailsync.core.mail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale

/** BUG-35: the rules of [resolveDateOrder], one by one, and the region. Made-up data only. */
class Bug35DateOrderRulesTest {

    private val lineRe = buildLineRegex("([0-9]{1,2}/[0-9]{1,2}/[0-9]{2,4})\\s([0-9]{1,2}:[0-9]{2})")

    private fun l(date: String, who: String = "Meera Iyer") = "$date 10:00 - $who: text"

    private fun order(lines: List<String>, file: Long = 0L, now: Long = millis(2026, 12, 25), region: String? = null) =
        resolveDateOrder(lines, lineRe, "plain_24h", file, now, region)

    private fun millis(y: Int, m: Int, d: Int) = LocalDate.of(y, m, d).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()

    // -- rule a ------------------------------------------------------------------------------------

    @Test
    fun ruleA_theFirstLineDecidesWhenOnlyOneReadingIsARealDate() {
        assertEquals("MDY", order(listOf(l("12/25/26"), l("01/02/26"))))
        assertEquals("DMY", order(listOf(l("25/12/26"), l("01/02/26"))))
    }

    @Test
    fun ruleA_aPastedBlockLargerThanTheRestOfASmallChatDoesNotOutvoteIt() {
        val pasted = (1..8).map { l("%02d/11/26".format(13 + it)) }
        assertEquals("MDY", order(listOf(l("12/25/26")) + pasted.take(0) + listOf(l("12/26/26")) + pasted.map { l("27/12/26") }))
    }

    // -- rule b ------------------------------------------------------------------------------------

    @Test
    fun ruleB_fewerImpossibleDatesWinsInBothDirections() {
        val monthFirst = (1..10).map { l("01/%02d/26".format(it + 12)) } + l("20/01/26")
        assertEquals("MDY", order(listOf(l("01/01/26")) + monthFirst))
        val dayFirst = (1..10).map { l("%02d/01/26".format(it + 12)) } + l("01/20/26")
        assertEquals("DMY", order(listOf(l("01/01/26")) + dayFirst))
    }

    @Test
    fun ruleB_aLineImpossibleInBothOrdersCountsForNeither() {
        val lines = listOf(l("01/01/26"), l("31/31/26"), l("02/13/26"), l("00/00/26"))
        assertEquals("MDY", order(lines))
    }

    // -- rule c ------------------------------------------------------------------------------------

    @Test
    fun ruleC_stepsBackAlone() {
        // Every date is real in both orders. Month first runs 03 Jan, 04 Feb, 05 Mar ... forward;
        // read day first the same lines jump around (1 Mar, 2 Apr, 3 Jan ...).
        val lines = listOf("03/01/26", "04/01/26", "05/01/26", "06/01/26", "01/02/26", "02/02/26", "03/02/26")
        // Read day first: 3 Jan, 4 Jan ... 6 Jan, 1 Feb ... forward. Read month first: Mar 1, Apr 1, May 1, Jun 1, Jan 2: steps back.
        assertEquals("DMY", order(lines.map { l(it) }))
        val back = listOf("01/03/26", "01/04/26", "01/05/26", "01/06/26", "02/01/26", "02/02/26", "02/03/26")
        assertEquals("MDY", order(back.map { l(it) }))
    }

    @Test
    fun ruleC_theFutureAlone() {
        // A file saved on 20 Jan 2026 holds 02/03/26: month first is 3 Feb (fine), day first is 2 Mar (too far ahead).
        val lines = listOf(l("02/03/26"), l("02/03/26"))
        assertEquals("MDY", order(lines, file = millis(2026, 1, 20), now = millis(2026, 12, 25)))
        // Saved on 20 Mar 2026: both fine, so rule d/e (day first).
        assertEquals("DMY", order(lines, file = millis(2026, 3, 20), now = millis(2026, 12, 25)))
    }

    @Test
    fun ruleC_aFileTimeLaterThanNowIsReplacedByNow() {
        val lines = listOf(l("02/03/26"), l("02/03/26"))
        assertEquals("MDY", order(lines, file = millis(2030, 1, 1), now = millis(2026, 1, 20)))
        assertEquals("MDY", order(lines, file = 0L, now = millis(2026, 1, 20)))
    }

    // -- rule d and e ------------------------------------------------------------------------------

    @Test
    fun ruleD_theRegionDecidesWhatNothingElseSettles() {
        val lines = listOf(l("01/02/26"), l("02/02/26"))
        assertEquals("MDY", order(lines, region = "MDY"))
        assertEquals("DMY", order(lines, region = "DMY"))
        assertEquals("DMY", order(lines, region = null))
    }

    @Test
    fun ruleD_aYearFirstRegionGivesNone() {
        assertNull(dateOrderOf(Locale.forLanguageTag("sv-SE")))
        assertNull(dateOrderOf(Locale.forLanguageTag("ja-JP")))
    }

    @Test
    fun region_usAndIndia() {
        assertEquals("MDY", dateOrderOf(Locale.US))
        assertEquals("DMY", dateOrderOf(Locale.forLanguageTag("en-IN")))
        assertEquals("DMY", dateOrderOf(Locale.UK))
    }

    @Test
    fun ruleE_dayFirstWhenNothingIsKnown() {
        assertEquals(DATE_ORDER, order(listOf(l("01/02/26"))))
        assertEquals(DATE_ORDER, order(emptyList()))
    }

    @Test
    fun theProviderDefaultsToNoRegionAndIsReadAtEveryCall() {
        val old = DateOrderRegion.provider
        try {
            assertNull(DateOrderRegion.current())
            var v: String? = "MDY"
            DateOrderRegion.provider = { v }
            assertEquals("MDY", DateOrderRegion.current())
            v = "DMY"
            assertEquals("DMY", DateOrderRegion.current())
            v = "xx"
            assertNull(DateOrderRegion.current())
            DateOrderRegion.provider = { throw IllegalStateException("boom") }
            assertNull(DateOrderRegion.current())
        } finally {
            DateOrderRegion.provider = old
        }
        assertTrue(LocalDateTime.now().year > 2000)
    }
}
