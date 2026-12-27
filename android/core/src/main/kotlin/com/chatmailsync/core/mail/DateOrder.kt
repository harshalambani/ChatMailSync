package com.chatmailsync.core.mail

import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.chrono.IsoChronology
import java.time.format.DateTimeFormatterBuilder
import java.time.format.FormatStyle
import java.util.Locale
import java.util.regex.Pattern

/*
 * BUG-35: works out whether an export writes the day first ("DMY") or the month first ("MDY").
 *
 * The whole file decides. The first rule that decides wins:
 *  a. the FIRST date line: if its date is a real one in exactly one of the two orders, that order;
 *  b. over ALL date lines: the order with fewer impossible dates (a line impossible in both orders
 *     counts for neither);
 *  c. equal: the order with fewer implausible lines (more than one day before the previous possible
 *     date line in the same order, or later than the export can hold);
 *  d. equal: the phone's region ([DateOrderRegion]);
 *  e. [DATE_ORDER] (day first).
 *
 * BUG-43: dates with dots are always day first, and dates that start with the year are read as day, month, year by
 * [dateParts]. Dates with slashes and no comma go through the rules above without rule d, and so (BUG-46) do the
 * other styles of DateStyles.kt that may be read either way.
 */

/** One line that matches the format's line pattern (system lines included), read once. */
internal class DateLineHit(val date: String, val time: String, val contentStart: Int, val contentEnd: Int)

/** Matches each line once. Entry i is null when line i is not a date line. */
internal fun scanDateLines(cleaned: List<String>, lineRe: Pattern): Array<DateLineHit?> {
    val out = arrayOfNulls<DateLineHit>(cleaned.size)
    for (i in cleaned.indices) {
        val m = lineRe.matcher(cleaned[i])
        if (m.lookingAt() && m.matches()) out[i] = DateLineHit(m.group(1), m.group(2), m.start(3), m.end(3))
    }
    return out
}

/**
 * The phone's region, read once per process from the app. The default is "no region", so a test on
 * a machine never depends on that machine's settings. The provider is asked at every call.
 */
object DateOrderRegion {
    @Volatile
    var provider: () -> String? = { null }

    fun current(): String? = try {
        provider()?.takeIf { it == "DMY" || it == "MDY" }
    } catch (e: RuntimeException) {
        null
    }
}

/**
 * "MDY" when the locale's short date writes the month before the day, "DMY" when the day comes
 * first, null when it starts with the year (or cannot be told).
 */
fun dateOrderOf(locale: Locale): String? {
    val pattern = try {
        DateTimeFormatterBuilder.getLocalizedDateTimePattern(FormatStyle.SHORT, null, IsoChronology.INSTANCE, locale)
    } catch (e: RuntimeException) {
        return null
    }
    var inQuote = false
    for (c in pattern) {
        if (c == '\'') {
            inQuote = !inQuote
            continue
        }
        if (inQuote) continue
        when (c) {
            'd' -> return "DMY"
            'M', 'L' -> return "MDY"
            'y', 'u', 'Y' -> return null
        }
    }
    return null
}

/** The pieces of a date as the line pattern of [formatKey] captured it; year first is turned round to day, month, year. */
internal fun dateParts(date: String, formatKey: String): List<String> = when (formatKey) {
    "dash_24h" -> date.split("-")
    DOTTED_24H, DOTTED_NOCOMMA_24H -> date.split(".")
    ISO_24H -> date.split("-").reversed()
    YEAR_SLASH_24H -> date.split("/").reversed()
    HYPHEN_SHORT_24H -> date.split("-")
    else -> date.split("/")
}

private val ALWAYS_DAY_FIRST = setOf(DOTTED_24H, DOTTED_NOCOMMA_24H, ISO_24H, YEAR_SLASH_24H)
private val REGION_NOT_ASKED = setOf(SLASH_NOCOMMA_24H, SLASH_DOT_24H, HYPHEN_SHORT_24H, ARABIC_COMMA_24H)

/** BUG-43: WhatsApp did not exist before this day. */
private val OLDEST_DATE: LocalDate = LocalDate.of(2009, 1, 1)

/** BUG-43: more than the 2 days of [StoredTime], because a phone whose clock is behind must not refuse a good chat. */
private const val FUTURE_DATE_DAYS = 366L

private const val MIN_ODD_LINES = 3
private const val ODD_LINES_SHARE = 10

/**
 * BUG-43: true when the dates of an export, read in [order], make no sense: every real date is odd (before 2009, or
 * more than a year after [nowMillis]), or at least [MIN_ODD_LINES] are odd and they are a tenth of the real dates or
 * more. Such a file writes its dates in a way the app does not know (year first, or another calendar). A date that is
 * impossible in [order] is not counted here (BUG-35 counts it).
 */
internal fun datesMakeNoSense(hits: Array<DateLineHit?>, formatKey: String, order: String, nowMillis: Long): Boolean {
    val latest = Instant.ofEpochMilli(nowMillis).atZone(ZoneId.systemDefault()).toLocalDate().plusDays(FUTURE_DATE_DAYS)
    var real = 0
    var odd = 0
    for (hit in hits) {
        if (hit == null) continue
        val parts = dateParts(hit.date, formatKey)
        val a = parts.getOrNull(0)?.toIntOrNull() ?: continue
        val b = parts.getOrNull(1)?.toIntOrNull() ?: continue
        val y = parts.getOrNull(2)?.toIntOrNull() ?: continue
        val date = (if (order == "DMY") realDate(yearOf(y), b, a) else realDate(yearOf(y), a, b)) ?: continue
        real++
        if (date.isBefore(OLDEST_DATE) || date.isAfter(latest)) odd++
    }
    return odd > 0 && (odd == real || (odd >= MIN_ODD_LINES && odd * ODD_LINES_SHARE >= real))
}

private fun yearOf(raw: Int): Int = when {
    raw >= 100 -> raw
    raw < 50 -> 2000 + raw
    else -> 1900 + raw
}

private fun realDate(year: Int, month: Int, day: Int): LocalDate? {
    if (month !in 1..12 || day < 1) return null
    if (day > YearMonth.of(year, month).lengthOfMonth()) return null
    return LocalDate.of(year, month, day)
}

/**
 * Public entry for a list of raw lines. [fileTimeMillis] is the file's own time (0 when unknown);
 * [nowMillis] and [region] default to the clock and the app's region provider.
 */
fun resolveDateOrder(
    lines: List<String>,
    lineRe: Pattern,
    formatKey: String,
    fileTimeMillis: Long = 0L,
    nowMillis: Long = System.currentTimeMillis(),
    region: String? = DateOrderRegion.current(),
): String {
    val cleaned = lines.map { cleanText(it) }
    return resolveDateOrderFrom(scanDateLines(cleaned, lineRe), formatKey, fileTimeMillis, nowMillis, region)
}

internal fun resolveDateOrderFrom(
    hits: Array<DateLineHit?>,
    formatKey: String,
    fileTimeMillis: Long,
    nowMillis: Long,
    region: String?,
): String {
    if (formatKey in ALWAYS_DAY_FIRST) return "DMY"
    val fileMillis = if (fileTimeMillis <= 0L || fileTimeMillis > nowMillis) nowMillis else fileTimeMillis
    val latest = Instant.ofEpochMilli(fileMillis).atZone(ZoneId.systemDefault()).toLocalDate()
        .plusDays(StoredTime.FUTURE_LIMIT_DAYS)

    var impossibleDmy = 0
    var impossibleMdy = 0
    var oddDmy = 0
    var oddMdy = 0
    var prevDmy: LocalDate? = null
    var prevMdy: LocalDate? = null
    var first = true

    for (hit in hits) {
        if (hit == null) continue
        val parts = dateParts(hit.date, formatKey)
        val a = parts.getOrNull(0)?.toIntOrNull()
        val b = parts.getOrNull(1)?.toIntOrNull()
        val y = parts.getOrNull(2)?.toIntOrNull()
        val dmy = if (a != null && b != null && y != null) realDate(yearOf(y), b, a) else null
        val mdy = if (a != null && b != null && y != null) realDate(yearOf(y), a, b) else null

        // Rule a: the first date line alone decides when only one reading is a real date.
        if (first) {
            first = false
            if (dmy != null && mdy == null) return "DMY"
            if (mdy != null && dmy == null) return "MDY"
        }
        // A line impossible in both orders counts for neither.
        if (dmy == null && mdy == null) continue
        if (dmy == null) impossibleDmy++
        if (mdy == null) impossibleMdy++
        if (dmy != null) {
            val p = prevDmy
            if ((p != null && dmy.isBefore(p.minusDays(1))) || dmy.isAfter(latest)) oddDmy++
            prevDmy = dmy
        }
        if (mdy != null) {
            val p = prevMdy
            if ((p != null && mdy.isBefore(p.minusDays(1))) || mdy.isAfter(latest)) oddMdy++
            prevMdy = mdy
        }
    }

    if (impossibleDmy != impossibleMdy) return if (impossibleDmy < impossibleMdy) "DMY" else "MDY"
    if (oddDmy != oddMdy) return if (oddDmy < oddMdy) "DMY" else "MDY"
    // BUG-43: no language is known that writes the month first without a comma, so the phone's region is not asked.
    if (region != null && formatKey !in REGION_NOT_ASKED) return region
    return DATE_ORDER
}
