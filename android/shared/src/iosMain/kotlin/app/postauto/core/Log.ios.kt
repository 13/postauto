package app.postauto.core

import platform.Foundation.NSLog

actual fun log(message: String) {
    NSLog("postauto: %@", message)
}
