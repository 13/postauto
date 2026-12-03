package app.postauto.presentation

/** Static facts for the About screen, shared by both apps. Version and build come from each platform's build. */
object AboutInfo {
    const val SOURCE_URL = "https://github.com/13/postauto"
    const val LICENCE = "MIT"

    data class Library(val name: String, val licence: String)

    /** Third-party code shipped in the apps (keep in step with gradle/libs.versions.toml). */
    val libraries = listOf(
        Library("Kotlin standard library", "Apache-2.0"),
        Library("kotlinx.coroutines", "Apache-2.0"),
        Library("kotlinx.serialization", "Apache-2.0"),
        Library("kotlinx-datetime", "Apache-2.0"),
        Library("kotlinx atomicfu", "Apache-2.0"),
        Library("Ktor", "Apache-2.0"),
        Library("Okio", "Apache-2.0"),
        Library("Multiplatform Settings", "Apache-2.0"),
        Library("AndroidX (Compose, Lifecycle, WorkManager, Glance, SQLite)", "Apache-2.0"),
        Library("SQLite", "Public domain"),
    )
}
