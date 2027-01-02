buildscript {
    repositories { google(); mavenCentral() }
    dependencies {
        // D8/R8 novo: litertlm 0.21.0 traz class files Java 25 (major 69),
        // que o D8 do AGP 8.7.2 nao le.
        classpath("com.android.tools:r8:8.13.19") { version { strictly("8.13.19") } }
    }
}

plugins {
    id("com.android.application") version "8.13.2" apply false
    id("org.jetbrains.kotlin.android") version "2.3.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.3.21" apply false
}
