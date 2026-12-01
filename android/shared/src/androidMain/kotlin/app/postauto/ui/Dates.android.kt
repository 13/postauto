package app.postauto.ui

import kotlinx.datetime.LocalDate
import kotlinx.datetime.toJavaLocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

actual fun LocalDate.mediumDate(): String = toJavaLocalDate().format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))

actual fun LocalDate.shortDate(): String = toJavaLocalDate().format(DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT))
