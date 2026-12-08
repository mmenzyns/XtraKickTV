import java.util.Properties

// Versions come from semantic-release (Conventional Commits, see .releaserc.json): the release workflow passes
// -PVERSION_NAME=<x.y.z>. A local build takes the version of the last release tag (v<x.y.z>) with "-dev".
fun gitOutput(vararg args: String): String? = runCatching {
    ProcessBuilder("git", *args)
        .directory(rootDir)
        .redirectErrorStream(true)
        .start()
        .inputStream.bufferedReader().use { it.readText().trim() }
}.getOrNull()?.takeIf { it.isNotEmpty() && !it.startsWith("fatal") }

val releaseVersion: String = (project.findProperty("VERSION_NAME") as String?)
    ?: gitOutput("describe", "--tags", "--abbrev=0", "--match", "v[0-9]*.[0-9]*.[0-9]*", "--exclude", "*-*")
        ?.removePrefix("v")?.let { "$it-dev" }
    ?: "0.0.0-dev"

// versionCode must grow with every release: major * 1 000 000 + minor * 1 000 + patch (1.2.3 -> 1002003).
// Older builds used the commit count (below 1 000 000), so every new version installs over them.
val releaseVersionCode: Int = (project.findProperty("VERSION_CODE") as String?)?.toIntOrNull()
    ?: Regex("""^(\d+)\.(\d+)\.(\d+)""").find(releaseVersion)?.destructured?.let { (major, minor, patch) ->
        major.toInt() * 1_000_000 + minor.toInt() * 1_000 + patch.toInt()
    }
    ?: 1

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.parcelize)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.navigation.safeargs)
}

kotlin {
    jvmToolchain(21)
}

android {
    signingConfigs {
        getByName("debug") {
            keyAlias = "debug"
            keyPassword = "123456"
            storeFile = file("debug-keystore.jks")
            storePassword = "123456"
        }
        // Optional production release key (from CI secrets); falls back to the committed
        // debug keystore — the same one XtraATV uses — so local builds and CI installs
        // stay interchangeable without any secrets.
        create("release") {
            val releaseStoreFile = (project.findProperty("RELEASE_KEYSTORE_FILE") as String?)
                ?.takeIf { it.isNotBlank() }
                ?.let { file(it) }
                ?.takeIf { it.isFile }
            if (releaseStoreFile != null) {
                storeFile = releaseStoreFile
                storePassword = (project.findProperty("RELEASE_KEYSTORE_PASSWORD") as String?) ?: "123456"
                keyAlias = (project.findProperty("RELEASE_KEY_ALIAS") as String?) ?: "debug"
                keyPassword = (project.findProperty("RELEASE_KEY_PASSWORD") as String?) ?: "123456"
            } else {
                storeFile = file("debug-keystore.jks")
                storePassword = "123456"
                keyAlias = "debug"
                keyPassword = "123456"
            }
        }
    }
    namespace = "com.github.andreyasadchy.xtra"
    compileSdk = 37

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
    }

    defaultConfig {
        // own package: installs next to the original Xtra / XtraATV / Xtra-Kick
        applicationId = "com.xtrakick.tv"
        minSdk = 24
        targetSdk = 37
        versionCode = releaseVersionCode
        versionName = releaseVersion
        // Kick OAuth: only public values, from local.properties (empty without it). A client secret never goes in the app.
        val localProperties = Properties().apply {
            val file = rootProject.file("local.properties")
            if (file.isFile) file.inputStream().use { load(it) }
        }
        listOf("KICK_CLIENT_ID", "KICK_TOKEN_ENDPOINT").forEach { name ->
            val value = localProperties.getProperty(name).orEmpty().trim().replace("\\", "\\\\").replace("\"", "\\\"")
            buildConfigField("String", name, "\"$value\"")
        }
        buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", "\"${(project.findProperty("GOOGLE_WEB_CLIENT_ID") as String?).orEmpty()}\"")
        buildConfigField("String", "KICK_VIEWER_CLIENT_TOKEN", "\"${(project.findProperty("KICK_VIEWER_CLIENT_TOKEN") as String?).orEmpty()}\"")
        val releaseNotesFile = rootProject.file("docs/release-notes.md")
        val escapedReleaseNotes = (if (releaseNotesFile.isFile) releaseNotesFile.readText(Charsets.UTF_8) else "")
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\r", "")
            .replace("\n", "\\n")
        buildConfigField("String", "RELEASE_NOTES", "\"$escapedReleaseNotes\"")
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-DEBUG"
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            isShrinkResources = true
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
        }
    }
    buildFeatures {
        buildConfig = true
        compose = true
        viewBinding = true
    }
    androidResources {
        generateLocaleConfig = true
    }
    lint {
        disable += "ContentDescription"
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
    packaging.jniLibs.excludes.addAll(listOf(
        "lib/x86/libtranslate_jni.so",
        "lib/x86/liblanguage_id_l2c_jni.so",
        "lib/x86_64/libtranslate_jni.so",
        "lib/x86_64/liblanguage_id_l2c_jni.so",
        "lib/armeabi-v7a/libtranslate_jni.so",
        "lib/armeabi-v7a/liblanguage_id_l2c_jni.so",
    ))
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    coreLibraryDesugaring(libs.desugar.jdk.libs)
    compileOnly("com.google.j2objc:j2objc-annotations:3.0.0") // OkHttpDataSource SettableFuture
    implementation("com.google.mlkit:language-id:17.0.6")
    implementation("com.google.mlkit:translate:17.0.3")

    implementation(libs.material)
    implementation(libs.markwon.core)
    implementation(libs.markwon.linkify)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui)
    implementation(libs.activity.compose)
    implementation(libs.tv.material)

    implementation(libs.activity)
    implementation(libs.appcompat)
    implementation(libs.constraintlayout)
    implementation(libs.coordinatorlayout)
    implementation(libs.core)
    implementation(libs.fragment)
    implementation(libs.lifecycle.service)
    implementation(libs.lifecycle.viewmodel)
    implementation(libs.navigation.fragment)
    implementation(libs.navigation.ui)
    implementation(libs.paging.runtime)
    implementation(libs.preference.ktx)
    implementation(libs.recyclerview)
    implementation(libs.room.runtime)
    ksp(libs.room.compiler)
    implementation(libs.room.paging)
    implementation(libs.swiperefreshlayout)
    implementation(libs.viewpager2)
    implementation(libs.webkit)
    implementation(libs.work.runtime)

    implementation(libs.cronet.api)
    implementation(libs.okhttp)
    implementation(libs.okhttp.logging)
    implementation(libs.conscrypt)
    implementation(libs.serialization.json)

    implementation(libs.media3.exoplayer)
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.ui)
    implementation(libs.media3.session)

    implementation(libs.coil)
    implementation(libs.coil.compose)
    implementation(libs.coil.gif)
    implementation(libs.coil.okhttp)
    implementation(libs.coil.svg)

    implementation(libs.glide)
    ksp(libs.glide.ksp)
    implementation(libs.glide.okhttp)
    implementation(libs.glide.webpdecoder)

    implementation(libs.coroutines)
    testImplementation("junit:junit:4.13.2")
}

// Delete large build log files from ~/.gradle/daemon/X.X/daemon-XXX.out.log
// Source: https://discuss.gradle.org/t/gradle-daemon-produces-a-lot-of-logs/9905
File("${project.gradle.gradleUserHomeDir.absolutePath}/daemon/${project.gradle.gradleVersion}").listFiles()?.forEach {
    if (it.name.endsWith(".out.log")) {
        // println("Deleting gradle log file: $it") // Optional debug output
        it.delete()
    }
}