package app.postauto.core

import platform.Foundation.NSLog

actual fun platformLog(level: Char, tag: String, message: String) {
    NSLog("postauto %@ %@: %@", level.toString(), tag, message)
}
