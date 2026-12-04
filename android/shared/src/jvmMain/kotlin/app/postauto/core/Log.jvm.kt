package app.postauto.core

actual fun platformLog(level: Char, tag: String, message: String) {
    System.err.println("postauto $level $tag: $message")
}
