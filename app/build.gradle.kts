plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
}

android {
    namespace = "app.mybooks"
    compileSdk = 36
    // Keep release symbol stripping reproducible across AGP upgrades.
    ndkVersion = "27.0.12077973"
    defaultConfig {
        applicationId = "no.nixo.kvekk"
        minSdk = 26
        targetSdk = 36
        versionCode = 131
        versionName = "2026.12.25.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }
    flavorDimensions += "distribution"
    productFlavors {
        create("direct") {
            dimension = "distribution"
            buildConfigField("boolean", "PLAY_DISTRIBUTION", "false")
        }
        create("play") {
            dimension = "distribution"
            buildConfigField("boolean", "PLAY_DISTRIBUTION", "true")
            providers.gradleProperty("playVersionCode").orNull?.toIntOrNull()?.let { versionCode = it }
            providers.gradleProperty("playVersionName").orNull?.takeIf { it.isNotBlank() }?.let { versionName = it }
        }
        create("fdroid") {
            dimension = "distribution"
            buildConfigField("boolean", "PLAY_DISTRIBUTION", "false")
        }
    }
    val releaseKeystorePath = providers.environmentVariable("RELEASE_KEYSTORE_PATH").orNull?.takeIf { it.isNotBlank() }
    signingConfigs {
        create("release") {
            storeFile = releaseKeystorePath?.let { file(it) }
            storePassword = providers.environmentVariable("RELEASE_KEYSTORE_PASSWORD").orNull
            keyAlias = providers.environmentVariable("RELEASE_KEY_ALIAS").orNull
            keyPassword = providers.environmentVariable("RELEASE_KEY_PASSWORD").orNull
        }
    }
    buildTypes {
        getByName("release") {
            if (releaseKeystorePath != null) {
                signingConfig = signingConfigs.getByName("release")
            }
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    // The release packager opts in; ordinary debug installs keep one APK.
    splits {
        abi {
            isEnable = providers.gradleProperty("releaseApkSplits").orNull == "true"
            reset()
            include("arm64-v8a", "x86_64")
            isUniversalApk = true
        }
    }
    buildFeatures { compose = true; buildConfig = true }
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    testOptions { unitTests.isReturnDefaultValues = true }
    listOf("direct", "play").forEach { flavor ->
        sourceSets[flavor].kotlin.directories.add("src/cast/java")
        sourceSets[flavor].kotlin.directories.add("src/genai/java")
    }
    listOf("direct", "fdroid").forEach { flavor ->
        sourceSets[flavor].kotlin.directories.add("src/companion/java")
        sourceSets[flavor].res.directories.add("src/fullSources/res")
        sourceSets[flavor].assets.directories.add(rootProject.file("marketplace").path)
    }
    listOf("play", "fdroid").forEach { flavor ->
        sourceSets[flavor].kotlin.directories.add("src/noUpdates/java")
    }
    listOf("testDirect", "testFdroid").forEach { testSet ->
        sourceSets[testSet].kotlin.directories.add("src/testCompanion/java")
        sourceSets[testSet].resources.directories.add("src/testCompanion/resources")
    }
    listOf("testDirect", "testPlay").forEach { testSet ->
        sourceSets[testSet].kotlin.directories.add("src/testGenai/java")
    }
    sourceSets["androidTest"].assets.directories.add("$projectDir/schemas")
    packaging {
        jniLibs.useLegacyPackaging = true
        resources.excludes += setOf("META-INF/AL2.0", "META-INF/LGPL2.1", "META-INF/INDEX.LIST", "META-INF/DEPENDENCIES")
    }
}
androidComponents {
    if (providers.gradleProperty("enablePlay").orNull != "true") {
        beforeVariants(selector().withFlavor("distribution" to "play")) { it.enable = false }
    }
    if (providers.gradleProperty("enableFdroid").orNull != "true") {
        beforeVariants(selector().withFlavor("distribution" to "fdroid")) { it.enable = false }
    }
}
kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}
ksp { arg("room.schemaLocation", "$projectDir/schemas") }
dependencies {
    implementation(project(":shared-core"))
    implementation(platform("androidx.compose:compose-bom:2025.08.00"))
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.2")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.room:room-runtime:2.7.2")
    implementation("androidx.room:room-ktx:2.7.2")
    ksp("androidx.room:room-compiler:2.7.2")
    implementation("androidx.documentfile:documentfile:1.1.0")
    implementation("androidx.webkit:webkit:1.14.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jsoup:jsoup:1.21.2")
    implementation("io.coil-kt:coil-compose:2.7.0")
    val media3 = "1.8.0"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-exoplayer-dash:$media3")
    implementation("androidx.media3:media3-session:$media3")
    implementation("androidx.media:media:1.7.0")
    implementation("androidx.media3:media3-database:$media3")
    implementation("androidx.media3:media3-datasource:$media3")
    for (cfg in listOf("directImplementation", "playImplementation")) {
        add(cfg, files("libs/ffmpeg-audio-6.0.4.aar"))
        // Local AARs do not carry Maven transitive dependencies.
        add(cfg, "com.arthenica:smart-exception-java:0.2.1")
        add(cfg, "androidx.media3:media3-cast:$media3")
        add(cfg, "androidx.mediarouter:mediarouter:1.8.1")
    }
    // Gemini Nano through ML Kit GenAI Prompt needs Google's AICore; F-Droid ships the stub engine instead.
    for (cfg in listOf("directImplementation", "playImplementation")) {
        add(cfg, "com.google.mlkit:genai-prompt:1.0.0")
    }
    // F-Droid builds without checked-in binary blobs; Maven Central provides LGPL-3.0 FFmpegKit + smart-exception.
    add("fdroidImplementation", "dev.ffmpegkit-maintained:ffmpeg:6.0.4")
    implementation("org.libtorrent4j:libtorrent4j:2.1.0-39")
    implementation("org.libtorrent4j:libtorrent4j-android-arm64:2.1.0-39")
    implementation("org.libtorrent4j:libtorrent4j-android-x86_64:2.1.0-39")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    androidTestImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    androidTestImplementation("androidx.room:room-testing:2.7.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation(platform("androidx.compose:compose-bom:2025.08.00"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
