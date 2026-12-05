package app.postauto.ui

import kotlinx.datetime.LocalDate
import kotlinx.datetime.toJavaLocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

fun LocalDate.mediumDate(): String = toJavaLocalDate().format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))

fun LocalDate.shortDate(): String = toJavaLocalDate().format(DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT))

/** "Fr., 4. Dez." / "Fri, Dec 4": weekday, day and month in the platform's order for the current language. */
fun LocalDate.weekdayDate(): String {
    val locale = java.util.Locale.getDefault()
    val pattern = android.text.format.DateFormat.getBestDateTimePattern(locale, "EEEdMMM")
    return toJavaLocalDate().format(DateTimeFormatter.ofPattern(pattern, locale))
}
