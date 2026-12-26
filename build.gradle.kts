// Builds the app with the Android Gradle Plugin from src/, res/ and AndroidManifest.xml.
//
//   ./gradlew assembleRelease   → build-gradle/outputs/apk/release/pfand-counter-release.apk
//                                 (pfand-counter-release-unsigned.apk without keys/debug.keystore)
//
// Signed with keys/debug.keystore when it exists (a local key); without it the APK stays
// unsigned, which is what F-Droid wants: it builds from source and signs with its own key.
//
//   ./gradlew assembleRelease -PwithLocal   also compiles src-local/ (optional local extras, see
//                                           src/app/pfandcounter/ExtraSource.java and Addon.java)
//                                           and merges res-local/ over res/ (their texts, pictures
//                                           and layouts, and local wording of texts in res/).
// Without -PwithLocal neither src-local/ nor res-local/ is ever built in, even when they exist.
plugins {
    id("com.android.application") version "9.4.1"
}

// Gradle keeps its output in build-gradle/ (build/ belongs to an older build script).
layout.buildDirectory = file("build-gradle")

// The installed app's identity: app-id.local (one line, not in the
// repository) keeps an existing installation's id, otherwise the published one.
val appId = file("app-id.local").takeIf { it.isFile }
    ?.readLines()?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
    ?: "io.github.passport0819.pfandcounter"

val keystore = file("keys/debug.keystore")

// src-local/ only on explicit request: -PwithLocal (or -PwithLocal=true). Any other value stops.
val withLocal = providers.gradleProperty("withLocal").map {
    when (it.lowercase()) {
        "", "true" -> true
        "false" -> false
        else -> throw GradleException("-PwithLocal must be empty, true or false, not '$it'")
    }
}.getOrElse(false)
if (withLocal && !file("src-local").isDirectory) {
    throw GradleException("-PwithLocal given, but src-local/ does not exist")
}
logger.lifecycle(
    if (withLocal) "local source src-local/: included (-PwithLocal)"
    else "local source src-local/: not included (pass -PwithLocal to include it)"
)

android {
    namespace = "app.pfandcounter"
    compileSdk = 36
    // No fixed build tools: the plugin picks its own (F-Droid's build server has them). A computer
    // with only another version installed passes it on the command line: -PbuildTools=37.0.0
    providers.gradleProperty("buildTools").orNull?.let { buildToolsVersion = it }

    defaultConfig {
        applicationId = appId
        minSdk = 26
        targetSdk = 36
        // The only place of the version: AndroidManifest.xml carries none.
        versionCode = 8
        versionName = "1.5.1"
    }

    androidResources {
        // Only the app's own languages (the list in res/xml/locales_config.xml). The libraries bring
        // texts in about 80 more: they took a third of the download, and with them in the APK a phone
        // set to, say, Italian first and German second counted Italian as supported and showed the
        // app in English instead of German.
        localeFilters += listOf("en", "ar", "de", "es", "fa", "fr", "pl", "ru", "tr", "uk", "vi")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    sourceSets {
        getByName("main") {
            manifest.srcFile("AndroidManifest.xml")
            java.directories.clear()
            java.directories.add("src")
            if (withLocal) java.directories.add("src-local")
            res.directories.clear()
            res.directories.add("res")
        }
        // res-local/ in the build types' own source sets: those rank above main, so a string or
        // layout there replaces the one of the same name in res/ (in the same source set the two
        // would clash as duplicates).
        if (withLocal) {
            for (type in listOf("debug", "release")) {
                getByName(type) { res.directories.add("res-local") }
            }
        }
    }

    signingConfigs {
        if (keystore.isFile) {
            create("local") {
                storeFile = keystore
                storePassword = "android"
                keyAlias = "pfand"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        getByName("release") {
            // AppCompat and Material Components bring far more than the app uses: R8 drops the rest.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("local")
            // No commit id of the working copy inside the APK.
            vcsInfo { include = false }
        }
    }

    lint {
        // An error stops the build, here and on GitHub (release review 28.11.2026, F-001).
        abortOnError = true
        // assembleRelease alone runs no lint: lint runs as its own task, `./gradlew assembleRelease
        // lintRelease`, as the GitHub workflow does (CodeRabbit 28.11.2026).
        checkReleaseBuilds = false
    }

    packaging {
        // Compressed dex, so the download stays small.
        dex { useLegacyPackaging = true }
        // Read by kotlin-reflect only, which is not in the app.
        resources { excludes += "/kotlin/**.kotlin_builtins" }
    }

    dependenciesInfo {
        // No Google-encrypted dependency block in the APK (F-Droid asks for this).
        includeInApk = false
        includeInBundle = false
    }
}

dependencies {
    implementation("com.google.zxing:core:3.5.3")
    // Material 3 look: the activity and dialogs come from AppCompat, the design from Material Components.
    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("com.google.android.material:material:1.14.0")
}
