plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kmp.library)
}

kotlin {
    jvmToolchain(25)

    android {
        namespace = "app.postauto.shared"
        compileSdk {
            version = release(37) { minorApiLevel = 2 }
        }
        minSdk = 26
        // commonTest also runs on a device/emulator (connectedAndroidDeviceTest): the Android SQLite driver
        // behaves differently from the bundled one the JVM tests use.
        withDeviceTestBuilder { sourceSetTreeName = "test" }.configure {
            instrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        }
    }
    jvm() // only for the fast JVM test suite
    listOf(iosArm64(), iosSimulatorArm64()).forEach {
        it.binaries.framework {
            baseName = "Shared"
            isStatic = true
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation(libs.kotlinx.coroutines.core)
            api(libs.androidx.lifecycle.viewmodel)
            api(libs.kotlinx.datetime)
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.androidx.sqlite)
            implementation(libs.atomicfu)
            api(libs.okio)
            api(libs.ktor.client.core)
            api(libs.settings)
        }
        androidMain.dependencies {
            implementation(libs.androidx.sqlite.framework)
            implementation(libs.ktor.client.okhttp)
        }
        jvmMain.dependencies {
            implementation(libs.androidx.sqlite.bundled)
            implementation(libs.ktor.client.java)
        }
        iosMain.dependencies {
            implementation(libs.androidx.sqlite.bundled)
            implementation(libs.ktor.client.darwin)
        }
        iosTest.dependencies {
            implementation(libs.ktor.client.mock)
            implementation(libs.okio.fakefilesystem)
        }
        jvmTest.dependencies {
            implementation(project.dependencies.platform(libs.junit.bom))
            implementation(libs.junit.jupiter)
            runtimeOnly(libs.junit.platform.launcher)
            implementation(libs.ktor.client.mock)
            implementation(libs.okio.fakefilesystem)
        }
        getByName("androidDeviceTest").dependencies {
            implementation(libs.androidx.test.runner)
            implementation(libs.androidx.test.core)
            implementation(libs.androidx.test.ext.junit)
            implementation(libs.ktor.client.mock)
            implementation(libs.okio.fakefilesystem)
        }
        // Platform-free tests: run on the JVM here, on Android devices (androidDeviceTest) and on the iOS simulator (Mac).
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.settings.test)
        }
    }
}


tasks.named<Test>("jvmTest") {
    useJUnitPlatform()
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    systemProperty("gtfs.zip", System.getProperty("gtfs.zip") ?: "")
    // e.g. -Dtest.xmx=48m: how little heap the real-feed import needs (GtfsIntegrationTest).
    System.getProperty("test.xmx")?.let { maxHeapSize = it }
    systemProperty("efa.live", System.getProperty("efa.live") ?: "")
    systemProperty("gtfsrt.live", System.getProperty("gtfsrt.live") ?: "")
}

// iOS String Catalog from the single text source (shared/strings, Android format). Committed, so Xcode needs no Gradle run.
tasks.register<GenerateXcStrings>("generateIosStrings") {
    group = "build"
    description = "Writes iosApp/iosApp/Localizable.xcstrings and InfoPlist.xcstrings from shared/strings"
    sources = layout.projectDirectory.dir("strings")
    catalog = rootProject.layout.projectDirectory.file("iosApp/iosApp/Localizable.xcstrings")
    infoPlistCatalog = rootProject.layout.projectDirectory.file("iosApp/iosApp/InfoPlist.xcstrings")
}
