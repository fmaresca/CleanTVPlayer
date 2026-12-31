import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Properties
import java.util.TimeZone
import java.util.zip.ZipFile

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.google.devtools.ksp")
}

val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

fun releaseProp(name: String): String? =
    (project.findProperty(name) as? String)?.takeIf { it.isNotBlank() }
        ?: localProps.getProperty(name)?.takeIf { it.isNotBlank() }

fun secretConfigProp(name: String): String =
    (System.getenv(name)?.takeIf { it.isNotBlank() }
        ?: (project.findProperty(name) as? String)?.takeIf { it.isNotBlank() }
        ?: localProps.getProperty(name)?.takeIf { it.isNotBlank() }
        ?: "").trim()

fun String.escapeBuildConfig(): String =
    replace("\\", "\\\\").replace("\"", "\\\"")

val resolvedVersionCode = (project.findProperty("versionCode") as? String)?.toIntOrNull() ?: 129
val resolvedVersionName = (project.findProperty("versionName") as? String)?.takeIf { it.isNotBlank() } ?: "1.54.0"
val resolvedBuildDate: String = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
    timeZone = TimeZone.getTimeZone("UTC")
}.format(Date())

(project.findProperty("customBuildDir") as? String)?.takeIf { it.isNotBlank() }?.let {
    layout.buildDirectory.set(file(it))
}

android {
    namespace = "com.frank.cleantvplayer"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.frank.cleantvplayer"
        minSdk = 24
        targetSdk = 35
        versionCode = resolvedVersionCode
        versionName = resolvedVersionName

        androidResources {
            localeFilters += listOf("en", "th")
        }

        buildConfigField("String", "DEFAULT_SUBDL_API_KEY", "\"${secretConfigProp("SUBDL_API_KEY").escapeBuildConfig()}\"")
        buildConfigField("String", "DEFAULT_OPENSUBTITLES_API_KEY", "\"${secretConfigProp("OPENSUBTITLES_API_KEY").escapeBuildConfig()}\"")
        buildConfigField("String", "DEFAULT_GEMINI_API_KEY", "\"${secretConfigProp("GEMINI_API_KEY").escapeBuildConfig()}\"")
        // Cloud DVR / Google Drive integration disabled for v1.55.0+ — zero baked OAuth secrets in classes.dex
        buildConfigField("String", "GOOGLE_DRIVE_CLIENT_ID", "\"\"")
        buildConfigField("String", "GOOGLE_DRIVE_CLIENT_SECRET", "\"\"")
        // P0 security fix (v1.57.1): NEVER bake DVR_API_TOKEN into release BuildConfig; Keystore only at runtime.
        buildConfigField("String", "DVR_API_TOKEN", "\"\"")
        val tgBotToken = secretConfigProp("TELEGRAM_BUG_BOT_TOKEN").ifBlank { secretConfigProp("TELEGRAM_BOT_TOKEN") }
        val tgChatId = secretConfigProp("TELEGRAM_BUG_CHAT_ID").ifBlank { secretConfigProp("TELEGRAM_CHAT_ID") }
        buildConfigField("String", "TELEGRAM_BOT_TOKEN", "\"${tgBotToken.escapeBuildConfig()}\"")
        buildConfigField("String", "TELEGRAM_CHAT_ID", "\"${tgChatId.escapeBuildConfig()}\"")
        buildConfigField("String", "BUILD_DATE", "\"${resolvedBuildDate.escapeBuildConfig()}\"")
    }

    signingConfigs {
        create("release") {
            val storeFilePath = releaseProp("RELEASE_STORE_FILE")
            val storePass = releaseProp("RELEASE_STORE_PASSWORD")
            val alias = releaseProp("RELEASE_KEY_ALIAS")
            val keyPass = releaseProp("RELEASE_KEY_PASSWORD")
            if (storeFilePath != null) {
                storeFile = file(storeFilePath)
            }
            if (storePass != null) storePassword = storePass
            if (alias != null) keyAlias = alias
            if (keyPass != null) keyPassword = keyPass
            enableV1Signing = false
            enableV2Signing = true
            enableV3Signing = true
        }
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            vcsInfo {
                include = false
            }
        }
        debug {
        }
    }

    packaging {
        dex {
            useLegacyPackaging = true
        }
        resources {
            excludes += listOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/*.version",
                "/META-INF/**/LICENSE*",
                "/META-INF/**/NOTICE*",
                "/META-INF/version-control-info.textproto",
                "DebugProbesKt.bin",
                "kotlin/**/*.kotlin_builtins",
                "kotlin-tooling-metadata.json",
                "/*.properties"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.leanback:leanback:1.0.0")
    implementation("androidx.leanback:leanback-preference:1.0.0")

    // Guava Android
    implementation("com.google.guava:guava:33.0.0-android")

    // Media3 ExoPlayer (1.11.2 latest stable)
    val media3Version = "1.11.2"
    implementation("androidx.media3:media3-exoplayer:$media3Version")
    implementation("androidx.media3:media3-exoplayer-hls:$media3Version")
    implementation("androidx.media3:media3-exoplayer-dash:$media3Version")
    implementation("androidx.media3:media3-datasource-okhttp:$media3Version")
    implementation("androidx.media3:media3-session:$media3Version")
    implementation("androidx.media3:media3-transformer:$media3Version")
    implementation("androidx.media3:media3-effect:$media3Version")
    implementation("androidx.media3:media3-ui:$media3Version")
    implementation("androidx.media3:media3-common:$media3Version")

    // Networking & JSON
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:okhttp-dnsoverhttps:4.12.0")
    implementation("com.google.code.gson:gson:2.11.0")

    // WorkManager
    implementation("androidx.work:work-runtime-ktx:2.9.1")

    // Coroutines & Lifecycle
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.7")

    // Image loading for Leanback cards (Glide 5.0.10 + KSP AppGlideModule + OkHttp HTTP/2 pool)
    implementation("com.github.bumptech.glide:glide:5.0.10")
    ksp("com.github.bumptech.glide:ksp:5.0.10")
    implementation("com.github.bumptech.glide:okhttp3-integration:5.0.10")

    // Android TV Home Screen Channels
    implementation("androidx.tvprovider:tvprovider:1.0.0")

    // Google Cast Framework (Phone Mode Only)
    implementation("com.google.android.gms:play-services-cast-framework:21.5.0")

    // Encrypted Credential Storage (Remember Me)
    implementation("androidx.security:security-crypto:1.1.0-alpha06")

    // Unit Testing
    testImplementation("junit:junit:4.13.2")

    // Debug-only Hygiene (ZERO trace in release APK)
    debugImplementation("com.squareup.leakcanary:leakcanary-android:2.14")
}

gradle.taskGraph.whenReady {
    val runningRelease = allTasks.any { it.name.contains("Release", ignoreCase = true) }
    if (runningRelease) {
        val storePath = releaseProp("RELEASE_STORE_FILE")
            ?: throw GradleException("Missing RELEASE_STORE_FILE in local.properties for release signing.")
        releaseProp("RELEASE_STORE_PASSWORD")
            ?: throw GradleException("Missing RELEASE_STORE_PASSWORD in local.properties for release signing.")
        releaseProp("RELEASE_KEY_ALIAS")
            ?: throw GradleException("Missing RELEASE_KEY_ALIAS in local.properties for release signing.")
        releaseProp("RELEASE_KEY_PASSWORD")
            ?: throw GradleException("Missing RELEASE_KEY_PASSWORD in local.properties for release signing.")
        val resolvedStore = file(storePath)
        if (!resolvedStore.exists()) {
            throw GradleException("Release keystore not found at: ${resolvedStore.absolutePath}")
        }
    }
}

val copyVersionedReleaseApk by tasks.registering {
    val srcApk = layout.buildDirectory.file("outputs/apk/release/app-release.apk")
    val dstApk = layout.buildDirectory.file("outputs/apk/release/DaoTV-v${resolvedVersionName}-vc${resolvedVersionCode}.apk")
    val rootDstApk = rootProject.projectDir.parentFile?.let { file("${it.absolutePath}/DaoTV-v${resolvedVersionName}-vc${resolvedVersionCode}.apk") }
    mustRunAfter("packageRelease", "createReleaseApkListingFileRedirect")
    doLast {
        val src = srcApk.get().asFile
        if (src.exists()) {
            src.copyTo(dstApk.get().asFile, overwrite = true)
            if (rootDstApk != null) {
                src.copyTo(rootDstApk, overwrite = true)
            }
        }
    }
}

val sizeBudgetMaxApkBytes = (project.findProperty("sizeBudgetMaxApkBytes") as? String)?.toLongOrNull() ?: 5_100_000L
val sizeBudgetMaxDexBytes = (project.findProperty("sizeBudgetMaxDexBytes") as? String)?.toLongOrNull() ?: 3_200_000L

val verifyReleaseSizeBudget by tasks.registering {
    val srcApk = layout.buildDirectory.file("outputs/apk/release/app-release.apk")
    val maxBytes = sizeBudgetMaxApkBytes
    val maxDexBytes = sizeBudgetMaxDexBytes
    mustRunAfter("packageRelease", "createReleaseApkListingFileRedirect")
    doLast {
        val apk = srcApk.get().asFile
        if (!apk.exists()) return@doLast
        val len = apk.length()
        if (len > maxBytes) {
            throw GradleException("SIZE BUDGET FAILED: APK is $len B > $maxBytes B ceiling")
        }
        ZipFile(apk).use { zip ->
            val soFiles = zip.entries().asSequence().filter { it.name.endsWith(".so") }.map { it.name }.toList()
            if (soFiles.isNotEmpty()) {
                throw GradleException("SIZE BUDGET FAILED: Unexpected native .so files in APK: $soFiles")
            }
            val dexEntries = zip.entries().asSequence().filter { it.name.matches(Regex("classes\\d*\\.dex")) }.toList()
            val totalCompressedDex = dexEntries.sumOf { it.compressedSize }
            if (totalCompressedDex > maxDexBytes) {
                throw GradleException("SIZE BUDGET FAILED: Compressed dex is $totalCompressedDex B > $maxDexBytes B")
            }
            println("SIZE BUDGET OK: apk=$len B, compressedDex=$totalCompressedDex B, soFiles=0")
        }
    }
}

val verifyNoBakedDvrToken by tasks.registering {
    val buildConfigFile = layout.buildDirectory.file("generated/source/buildConfig/release/com/frank/cleantvplayer/BuildConfig.java")
    dependsOn("generateReleaseBuildConfig")
    doLast {
        val f = buildConfigFile.get().asFile
        if (f.exists()) {
            val content = f.readText()
            val match = Regex("public static final String DVR_API_TOKEN = \"([^\"]*)\";").find(content)
            if (match != null && match.groupValues[1].isNotEmpty()) {
                throw GradleException("SECURITY GATE FAILED: Non-empty DVR_API_TOKEN found in release BuildConfig!")
            }
            println("SECURITY GATE OK: release BuildConfig.DVR_API_TOKEN is empty.")
        }
    }
}

tasks.matching { it.name == "assembleRelease" }.configureEach {
    dependsOn(verifyNoBakedDvrToken)
    finalizedBy(copyVersionedReleaseApk, verifyReleaseSizeBudget)
}
