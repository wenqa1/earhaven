plugins {
    id("com.android.application") version "9.5.3" apply false
    // Align the compiler used by AGP's built-in Kotlin with Compose.
    id("org.jetbrains.kotlin.android") version "2.5.0" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0" apply false
}
