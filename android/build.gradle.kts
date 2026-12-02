plugins {
    id("com.android.application") version "9.5.2" apply false
    id("org.jetbrains.kotlin.android") version "2.4.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21" apply false
    // Plain JVM Kotlin, matching the app module's Kotlin version — used only
    // by :core, the Android-free module. No Android plugin: the
    // whole point of :core is that it builds without one, so it can ship
    // as ordinary Kotlin/JVM, which is how :app consumes it.
    kotlin("jvm") version "2.4.21" apply false
}
