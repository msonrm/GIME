plugins {
    // compileSdk 36 には 8.9.1 以上が要る（Gradle は 8.11.1 のままでよい）
    id("com.android.application") version "8.9.1" apply false
    id("org.jetbrains.kotlin.android") version "2.1.0" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.1.0" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "2.1.0" apply false
    // KSP の版は Kotlin 2.1.0 と厳密に一致させる必要がある
    id("com.google.devtools.ksp") version "2.1.0-1.0.29" apply false
}
