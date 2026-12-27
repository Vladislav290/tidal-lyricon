plugins {
    id("com.android.application") version "9.4.0" apply false
    // Puts Kotlin Gradle Plugin 2.4.21 on the classpath: the Lyricon SDK is built with Kotlin 2.4.21,
    // and AGP 9's built-in Kotlin uses the KGP version found on the classpath.
    id("org.jetbrains.kotlin.plugin.serialization") version "2.4.21" apply false
}
