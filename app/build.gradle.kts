import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.vtoxi.streamqube"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.vtoxi.streamqube"
        minSdk = 29
        targetSdk = 35
        versionCode = 18
        versionName = "2.9.1"
    }
    // A real release key, when ../keystore.properties exists (storeFile, storePassword, keyAlias, keyPassword).
    // Without it the debug key is used, as before, so existing installs keep updating.
    val keystore = rootProject.file("keystore.properties").takeIf { it.exists() }?.let { file ->
        Properties().apply { file.inputStream().use { load(it) } }
    }
    signingConfigs {
        if (keystore != null) create("release") {
            storeFile = rootProject.file(keystore.getProperty("storeFile"))
            storePassword = keystore.getProperty("storePassword")
            keyAlias = keystore.getProperty("keyAlias")
            keyPassword = keystore.getProperty("keyPassword")
        }
    }
    // "full" has Chromecast, which needs Google Play services; "foss" has no Google code at all
    flavorDimensions += "dist"
    productFlavors {
        create("full") { dimension = "dist" }
        create("foss") { dimension = "dist" }
    }
    // one smaller APK per processor type: arm64-v8a for nearly every phone, armeabi-v7a for old ones,
    // x86_64 for emulators and Chromebooks
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = false
        }
    }
    buildTypes {
        getByName("release") {
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // F-Droid and IzzyOnDroid rebuild and compare: no build-machine details in the APK
            vcsInfo { include = false }
        }
    }
    // the Google-encrypted dependency list in the signing block is not allowed in F-Droid builds
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
    // yt-dlp and ffmpeg are executed from the native lib dir, so they must be extracted
    packaging { jniLibs { useLegacyPackaging = true } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
// every APK needs its own version code: version * 10 + 1 armeabi-v7a, 2 arm64-v8a, 3 x86_64
androidComponents {
    onVariants { variant ->
        variant.outputs.forEach { output ->
            val abi = output.filters.find { it.filterType == com.android.build.api.variant.FilterConfiguration.FilterType.ABI }?.identifier
            val index = mapOf("armeabi-v7a" to 1, "arm64-v8a" to 2, "x86_64" to 3)[abi] ?: 0
            output.versionCode.set((android.defaultConfig.versionCode ?: 1) * 10 + index)
        }
    }
}

// the licence notices are shown in Settings > About, from the same file the repository has
val notices = tasks.register<Copy>("copyNotices") {
    from(rootProject.file("THIRD_PARTY.md"))
    into(layout.buildDirectory.dir("generated/notices"))
}
android.sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/notices"))
tasks.named("preBuild") { dependsOn(notices) }

dependencies {
    implementation("io.coil-kt:coil:2.7.0")
    implementation("androidx.media3:media3-exoplayer-hls:1.10.1")
    implementation("androidx.media3:media3-exoplayer-dash:1.10.1")
    implementation("androidx.media3:media3-exoplayer-smoothstreaming:1.10.1")
    implementation("androidx.media3:media3-exoplayer-rtsp:1.10.1")
    implementation("androidx.media3:media3-datasource-rtmp:1.10.1")
    implementation("androidx.media3:media3-exoplayer:1.10.1")
    implementation("androidx.media3:media3-session:1.10.1")
    implementation("androidx.media3:media3-ui:1.10.1")
    "fullImplementation"("androidx.media3:media3-cast:1.10.1")
    "fullImplementation"("androidx.mediarouter:mediarouter:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("androidx.work:work-runtime:2.10.0")
    implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:0.18.1")
    testImplementation("junit:junit:4.13.2")
}
