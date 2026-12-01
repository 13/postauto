package app.postauto.core

actual fun log(message: String) {
    System.err.println("postauto: $message")
}
