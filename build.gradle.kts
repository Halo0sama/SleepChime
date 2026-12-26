// Top-level build file. AGP 9.x ships built-in Kotlin support, so only the
// compose compiler plugin is applied in :app (same layout as the working
// yunque-voice / moontone projects on this machine).
plugins {
    id("com.android.application") version "9.5.3" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.3.21" apply false
}
