package app.postauto.ui

import kotlinx.datetime.LocalDate
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.TimeZone
import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSDateFormatterMediumStyle
import platform.Foundation.NSDateFormatterNoStyle
import platform.Foundation.NSDateFormatterShortStyle
import platform.Foundation.NSTimeZone
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.timeZoneForSecondsFromGMT

private fun LocalDate.format(style: ULong): String {
    val f = NSDateFormatter()
    f.dateStyle = style
    f.timeStyle = NSDateFormatterNoStyle
    f.timeZone = NSTimeZone.timeZoneForSecondsFromGMT(0)
    val seconds = atStartOfDayIn(TimeZone.UTC).epochSeconds.toDouble()
    return f.stringFromDate(NSDate.dateWithTimeIntervalSince1970(seconds))
}

actual fun LocalDate.mediumDate(): String = format(NSDateFormatterMediumStyle)

actual fun LocalDate.shortDate(): String = format(NSDateFormatterShortStyle)
