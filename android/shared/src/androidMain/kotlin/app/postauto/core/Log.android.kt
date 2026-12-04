package app.postauto.core

actual fun platformLog(level: Char, tag: String, message: String) {
    val t = "postauto/$tag"
    when (level) {
        'E' -> android.util.Log.e(t, message)
        'W' -> android.util.Log.w(t, message)
        else -> android.util.Log.i(t, message)
    }
}
