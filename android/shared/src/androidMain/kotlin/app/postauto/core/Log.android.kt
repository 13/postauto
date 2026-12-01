package app.postauto.core

actual fun log(message: String) {
    android.util.Log.i("postauto", message)
}
