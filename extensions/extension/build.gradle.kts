extension {
    name = "extensions/extension.mpe"
}

android {
    namespace = "com.messengram.extension"
}

// This extension is Java-only. Do not bundle Kotlin's standard library into the
// injected runtime DEX merely because the build plugin adds it transitively.
// Limit the exclusions to runtime classpaths; Gradle's own Kotlin tooling stays intact.
configurations.matching { it.name.endsWith("RuntimeClasspath") }.configureEach {
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib")
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib-jdk7")
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib-jdk8")
}

// Optional release-only build: remove the unused debug receiver implementation.
// The normal (including --debug) build continues to use the original class.
if (providers.gradleProperty("messengram.slimExtension").orNull == "true") {
    android.sourceSets.getByName("main").java.directories.add(file("src/releaseSlim/java").absolutePath)
    // Android's source-directory API doesn't expose exclude(). JavaCompile
    // does: filter the original file there, leaving ReleaseDebugStub.java.
    tasks.withType<org.gradle.api.tasks.compile.JavaCompile>().configureEach {
        exclude("**/DebugBridge.java")
    }
}
