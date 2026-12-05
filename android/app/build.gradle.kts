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

// In-app update from GitHub releases (sideloaded APK). -Ppostauto.selfUpdate=false for a Play Store build: no
// update checks, no UI, and no REQUEST_INSTALL_PACKAGES permission in the manifest.
val selfUpdate = providers.gradleProperty("postauto.selfUpdate").orNull?.toBooleanStrict() ?: true
// Debug builds only, for testing the update flow: where to ask for the latest release (GitHub API format).
val updateUrlOverride = providers.gradleProperty("postauto.updateUrl").orNull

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
        // -Ppostauto.versionCode/-Ppostauto.versionName: a newer build to test the in-app update with.
        versionCode = providers.gradleProperty("postauto.versionCode").orNull?.toInt() ?: 15
        versionName = providers.gradleProperty("postauto.versionName").orNull ?: "0.5.10"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "BUILD_DATE", "\"$buildDate\"")
        buildConfigField("String", "GIT_COMMIT", "\"$gitCommit\"")
        buildConfigField("boolean", "SELF_UPDATE", selfUpdate.toString())
        buildConfigField("String", "UPDATE_URL", "\"https://api.github.com/repos/13/postauto/releases/latest\"")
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
        if (!selfUpdate) {
            // Removes the install permission and the installer's result receiver (no product flavours: the CI task
            // names stay the same). A build-type manifest overrides main, and the app has no other per-type manifest.
            getByName("debug").manifest.srcFile("src/noSelfUpdate/AndroidManifest.xml")
            getByName("release").manifest.srcFile("src/noSelfUpdate/AndroidManifest.xml")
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
        debug {
            if (updateUrlOverride != null) buildConfigField("String", "UPDATE_URL", "\"$updateUrlOverride\"")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Never the debug key: without keystore.properties a release build fails (see below) or, if
            // explicitly allowed, produces an unsigned APK.
            signingConfig = signingConfigs.findByName("release")
        }
        // On-device benchmarks (-Ppostauto.bench=true connectedAndroidTest): release code paths, not debuggable (a
        // debuggable app runs far slower on ART), its own application id so the installed app and its data stay.
        create("bench") {
            initWith(getByName("release"))
            isMinifyEnabled = false
            isShrinkResources = false
            applicationIdSuffix = ".bench"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
    }
    if (providers.gradleProperty("postauto.bench").orNull == "true") testBuildType = "bench"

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
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

}
