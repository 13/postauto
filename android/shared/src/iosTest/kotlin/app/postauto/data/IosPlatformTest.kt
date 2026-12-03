package app.postauto.data

import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSNumber
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalForeignApi::class)
class IosPlatformTest {
    @Test
    fun appDirExcludedFromBackup() {
        val dir = IosPlatform().dataDir
        val url = NSURL.fileURLWithPath(dir.toString())
        val value = url.resourceValuesForKeys(listOf(NSURLIsExcludedFromBackupKey), null)
            ?.get(NSURLIsExcludedFromBackupKey) as? NSNumber
        assertEquals(true, value?.boolValue)
    }
}
