package app.postauto.data

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class DesktopDirsTest {
    private fun env(vararg kv: Pair<String, String>): (String) -> String? = mapOf(*kv)::get

    @Test fun linuxDefaultsToXdgLocations() {
        val d = DesktopDirs.resolve("Linux", "/home/u", env())
        assertEquals("/home/u/.local/share/postauto", d.data.toString())
        assertEquals("/home/u/.cache/postauto", d.cache.toString())
    }

    @Test fun linuxHonoursXdgVariables() {
        val d = DesktopDirs.resolve("Linux", "/home/u", env("XDG_DATA_HOME" to "/d", "XDG_CACHE_HOME" to "/c"))
        assertEquals("/d/postauto", d.data.toString())
        assertEquals("/c/postauto", d.cache.toString())
    }

    @Test fun macUsesLibrary() {
        val d = DesktopDirs.resolve("Mac OS X", "/Users/u", env())
        assertEquals("/Users/u/Library/Application Support/postauto", d.data.toString())
        assertEquals("/Users/u/Library/Caches/postauto", d.cache.toString())
    }

    @Test fun windowsUsesAppData() {
        val d = DesktopDirs.resolve("Windows 11", "C:\\Users\\u", env("APPDATA" to "C:\\Users\\u\\AppData\\Roaming", "LOCALAPPDATA" to "C:\\Users\\u\\AppData\\Local"))
        assertEquals("C:\\Users\\u\\AppData\\Roaming\\postauto", d.data.toString())
        assertEquals("C:\\Users\\u\\AppData\\Local\\postauto\\cache", d.cache.toString())
    }
}
