package app.postauto.core

import platform.Foundation.NSLog

actual fun platformLog(level: Char, tag: String, message: String) {
    // One preformatted line as the format (with % escaped): Kotlin/Native does not turn variadic Kotlin Strings into
    // NSStrings, so NSLog("%@", kotlinString) reads a bad pointer and crashes.
    NSLog("postauto $level $tag: $message".replace("%", "%%"))
}
