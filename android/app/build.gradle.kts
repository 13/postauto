import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

/** Today (UTC), as a value source so the configuration cache is redone when the day changes. */
abstract class BuildDate : ValueSource<String, ValueSourceParameters.None> {
    override fun obtain(): String = LocalDate.now(ZoneOffset.UTC).toString()
}

val buildDate = providers.of(BuildDate::class.java) {}.get()

/** Short hash of HEAD, "+dirty" with uncommitted changes; "unknown" outside a git checkout. */
fun git(vararg args: String): String? {
    val out = providers.exec {
        commandLine("git", *args)
        isIgnoreExitValue = true
    }
    return out.standardOutput.asText.get().trim().takeIf { out.result.get().exitValue == 0 }
}
val gitCommit = (git("rev-parse", "--short=10", "HEAD") ?: "unknown") +
    (if (git("status", "--porcelain", "--untracked-files=no").isNullOrEmpty()) "" else "+dirty")

// Release key: android/keystore.properties (not in git; a copy lives in ~/.config/postauto/).
val keystoreProps = rootProject.file("keystore.properties").takeIf { it.exists() }?.let { f ->
    Properties().apply { f.inputStream().use(::load) }
}

android {
    namespace = "app.postauto"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "app.postauto"
        minSdk = 26
        targetSdk = 37
        versionCode = 4
        versionName = "0.4.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "BUILD_DATE", "\"$buildDate\"")
        buildConfigField("String", "GIT_COMMIT", "\"$gitCommit\"")
    }

    androidResources {
        // res/xml/locales_config.xml: the per-app language list (Android 13+ system settings and our picker).
        localeFilters += listOf("en", "de", "it")
    }

    sourceSets {
        getByName("main") {
            // Shared with the iOS app: one copy of the stop names.
            assets.directories += "../shared/bundled"
            // The one source of every text; the iOS String Catalog is generated from the same files.
            res.directories += "../shared/strings"
        }
    }

    signingConfigs {
        if (keystoreProps != null) {
            create("release") {
                storeFile = file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Never the debug key: without keystore.properties a release build fails (see below) or, if
            // explicitly allowed, produces an unsigned APK.
            signingConfig = signingConfigs.findByName("release")
        }
    }

    packaging {
        // MapLibre's native library is ~13 MB per ABI: compressed in the APK (about a third of that) and extracted
        // on install, instead of 50 MB of uncompressed libraries in a universal APK.
        jniLibs { useLegacyPackaging = true }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    lint {
        warningsAsErrors = false
        abortOnError = true
        checkReleaseBuilds = true
    }

    testOptions {
        unitTests.all { it.useJUnitPlatform() }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_25
        targetCompatibility = JavaVersion.VERSION_25
    }

}

// A release build must be signed with the release key. CI opts out with -Ppostauto.allowUnsignedRelease=true
// (unsigned APK).
if (keystoreProps == null && findProperty("postauto.allowUnsignedRelease") != "true") {
    gradle.taskGraph.whenReady {
        if (allTasks.any { it.project == project && it.name in setOf("assembleRelease", "bundleRelease", "packageRelease") }) {
            throw GradleException("keystore.properties missing: release builds must be signed with the release key")
        }
    }
}

kotlin {
    jvmToolchain(25)
}

dependencies {
    implementation(project(":shared"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.glance.material3)
    // The ride map (details sheet): MapLibre with OpenFreeMap tiles, no key.
    implementation(libs.maplibre.android)
    testImplementation(kotlin("test-junit5"))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(kotlin("test"))

}
