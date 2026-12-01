package app.postauto.core

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO

actual val IO: CoroutineDispatcher = Dispatchers.IO
