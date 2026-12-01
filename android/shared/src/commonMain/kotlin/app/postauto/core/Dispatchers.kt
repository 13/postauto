package app.postauto.core

import kotlinx.coroutines.CoroutineDispatcher

/** Blocking I/O dispatcher (Dispatchers.IO is not in common code). */
expect val IO: CoroutineDispatcher
