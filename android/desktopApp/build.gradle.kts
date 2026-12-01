import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.compose)
}

kotlin {
    jvmToolchain(25)
}

dependencies {
    implementation(project(":shared"))
    implementation(libs.kotlinx.coroutines.swing)
}

compose.desktop {
    application {
        mainClass = "app.postauto.desktop.MainKt"
        jvmArgs += "--enable-native-access=ALL-UNNAMED"
        nativeDistributions {
            targetFormats(TargetFormat.Deb, TargetFormat.Rpm, TargetFormat.Dmg, TargetFormat.Msi)
            packageName = "postauto"
            packageVersion = "0.3.0"
            description = "South Tyrol bus and train departures, live and offline"
            // From suggestRuntimeModules, plus jdk.localedata for German/Italian date formats.
            modules("java.instrument", "java.management", "java.net.http", "java.prefs", "jdk.unsupported", "jdk.localedata")
        }
    }
}
