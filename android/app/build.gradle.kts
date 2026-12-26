plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "com.halo.music"
    compileSdk = 37
    buildToolsVersion = "36.0.0"
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "com.appy.music"
        minSdk = 29
        targetSdk = 36
        // The three properties are for trying an update out against a test server; a release leaves them alone.
        versionCode = (findProperty("appyCode") as String?)?.toInt() ?: 17
        versionName = findProperty("appyName") as String? ?: "1.1.0"
        buildConfigField("String", "UPDATES", "\"${findProperty("appyUpdates") ?: "https://api.github.com/repos/Velqoradevs/appy-music/releases?per_page=15"}\"")
        externalNativeBuild { cmake { arguments += "-DANDROID_STL=c++_static" } }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = true
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Signed with the local debug key so the APK installs directly.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    buildFeatures { compose = true; buildConfig = true }
    // The ONNX models are already dense; leaving them stored speeds up the first unpack.
    androidResources { noCompress += "onnx" }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
}

// The extractor's own Utils calls methods Android 12 and older lack; a patched copy lives in src.
val extractorRaw: Configuration by configurations.creating { isTransitive = false; isCanBeConsumed = false }
val extractorStripped = tasks.register<Jar>("stripExtractorUtils") {
    archiveFileName.set("extractor-noutils.jar")
    destinationDirectory.set(layout.buildDirectory.dir("stripped-libs"))
    val raw: FileCollection = extractorRaw
    from(raw.elements.map { files -> files.map { zipTree(it) } })
    exclude("org/schabi/newpipe/extractor/utils/Utils.class", "org/schabi/newpipe/extractor/utils/Utils$*.class")
}

dependencies {
    extractorRaw("com.github.TeamNewPipe:NewPipeExtractor:v0.26.3")
    implementation(files(extractorStripped))
    implementation("com.github.TeamNewPipe:nanojson:e9d656ddb49a412a5a0a5d5ef20ca7ef09549996")
    implementation("org.jsoup:jsoup:1.22.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.protobuf:protobuf-javalite:4.35.0")
    implementation("org.mozilla:rhino:1.8.1")
    implementation("org.mozilla:rhino-engine:1.8.1")
    compileOnly("com.google.code.findbugs:jsr305:3.0.2")

    // Liquid glass: Kyant0/AndroidLiquidGlass, the library am-glass is built on.
    implementation("io.github.kyant0:backdrop:2.0.1")
    implementation("io.github.kyant0:shapes:1.2.1")
    implementation("org.jetbrains.compose.foundation:foundation:1.12.0")
    implementation("org.jetbrains.compose.ui:ui:1.12.0")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.core:core-ktx:1.17.0")
    // Hands Android the list of code to compile ahead, which it otherwise only gets from the Play Store.
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")

    val media3 = "1.11.2"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-extractor:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-session:$media3")
    implementation("androidx.media3:media3-common:$media3")

    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    // BitChord's reduced ONNX Runtime: only the operators the two Automix models use.
    implementation(files("libs/onnxruntime-android-1.28.0-automix.aar"))

    testImplementation(kotlin("test-junit"))
}
