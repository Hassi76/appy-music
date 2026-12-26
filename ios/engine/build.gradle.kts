import org.jetbrains.kotlin.gradle.plugin.mpp.apple.XCFramework

// 2.2 is the last Kotlin that also builds on, and for, Intel Macs without complaint.
plugins { id("org.jetbrains.kotlin.multiplatform") version "2.2.21" }

// The mixing brain is not copied: it is compiled from the Android app's own files.
val shared = tasks.register<Sync>("shared") {
    from("../../android/app/src/main/java") {
        listOf("TransitionPlanner", "TransitionPolicy", "LoopMix", "TrackAnalysis").forEach { include("com/music/bitchord/playback/smart/$it.kt") }
        include("com/music/bitchord/data/sources/TrackMatcher.kt", "com/music/bitchord/data/model/Song.kt")
        listOf("MixRender", "BeatPhase").forEach { include("com/halo/music/automix/$it.kt") }
    }
    into(layout.buildDirectory.dir("shared"))
    // Kotlin on iPhone does not know \p{L} and \p{N}, only the kinds of letter and number they stand for.
    val short = "[^\\p{L}\\p{N}]"
    val long = "[^\\p{Lu}\\p{Ll}\\p{Lt}\\p{Lm}\\p{Lo}\\p{Nd}\\p{Nl}\\p{No}]"
    filesMatching("**/TrackMatcher.kt") { filter { it.replace(short, long) } }
    doLast {
        val matcher = destinationDir.walk().first { it.name == "TrackMatcher.kt" }.readText()
        check(long in matcher && "\\p{L}" !in matcher && "\\p{N}" !in matcher) { "TrackMatcher.kt has changed: look at its patterns again" }
    }
}

kotlin {
    val bundle = XCFramework("AppyEngine")
    listOf(iosArm64(), iosSimulatorArm64(), iosX64()).forEach { target ->
        target.binaries.framework {
            baseName = "AppyEngine"
            isStatic = true
            binaryOption("bundleId", "com.appy.music.engine")
            bundle.add(this)
        }
    }
    sourceSets {
        iosMain {
            kotlin.srcDir(shared)
            dependencies { implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0") }
        }
    }
}
