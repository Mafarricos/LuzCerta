// D8/R8: o litertlm-android 0.21.0 traz class files Java 25 (major 69),
// que o D8 embutido no AGP 8.7.2 não lê (:app:mergeExtDexDebug falha com
// "Unsupported class file major version 69"). Pôr o R8 8.13.19 no
// classpath do build substitui o D8/R8 embutido sem mudar AGP/Gradle/JDK
// nem a versão do modelo/runtime LiteRT-LM.
buildscript {
    repositories {
        google()
        mavenCentral()
    }
    dependencies {
        classpath("com.android.tools:r8:8.13.19")
    }
    configurations.getByName("classpath") {
        resolutionStrategy {
            force("com.android.tools:r8:8.13.19")
        }
    }
}

plugins {
    id("com.android.application") version "8.7.2" apply false
    id("org.jetbrains.kotlin.android") version "2.3.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.3.21" apply false
}
