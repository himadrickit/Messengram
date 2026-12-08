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
