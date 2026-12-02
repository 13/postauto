import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

/** Writes the iOS String Catalogs (app texts and Info.plist prompts) from Android-format string folders (values = en, values-de, values-it). */
abstract class GenerateXcStrings : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: DirectoryProperty

    @get:OutputFile
    abstract val catalog: RegularFileProperty

    /** System prompts (Info.plist keys), e.g. the location permission text. */
    @get:OutputFile
    abstract val infoPlistCatalog: RegularFileProperty

    @TaskAction
    fun generate() {
        val langs = mapOf("en" to "values", "de" to "values-de", "it" to "values-it")
            .mapValues { (_, dir) -> sources.file("$dir/strings.xml").get().asFile.readText() }
        catalog.get().asFile.writeText(XcStrings.convert(langs))
        infoPlistCatalog.get().asFile.writeText(XcStrings.infoPlist(langs, XcStrings.INFO_PLIST_KEYS))
    }
}
