import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "pt.mafarricos.luzcerta"
    compileSdk = 35

    defaultConfig {
        applicationId = "pt.mafarricos.luzcerta"
        minSdk = 26 // Fallback regex/manual/OCR em Android sem AICore; Gemini Nano só quando disponível
        targetSdk = 35
        versionCode = 27
        versionName = "0.4.8"
    }

    // Assinatura debug estável: keystore persistente fora do repo (../signing, ignorada).
    // Sem esse ficheiro (clone noutra máquina), cai para a debug keystore por defeito do Android.
    signingConfigs {
        create("stableDebug") {
            val propsFile = rootProject.file("../signing/signing.properties")
            if (propsFile.exists()) {
                val props = Properties()
                propsFile.inputStream().use { props.load(it) }
                storeFile = file(props.getProperty("storeFile"))
                storePassword = props.getProperty("storePassword")
                keyAlias = props.getProperty("keyAlias")
                keyPassword = props.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            val propsFile = rootProject.file("../signing/signing.properties")
            if (propsFile.exists()) {
                signingConfig = signingConfigs.getByName("stableDebug")
            }
        }
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }
    packaging { jniLibs { useLegacyPackaging = true; keepDebugSymbols += "**/libLiteRtDispatch_*.so" } }
    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    // ML Kit GenAI Prompt API (Gemini Nano via AICore)
    implementation("com.google.mlkit:genai-prompt:1.0.0-beta4")
    // LiteRT-LM (Gemma 3/4 local .litertlm para Pixel 9/10/11 e outros Android)
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.21.0")
    implementation("com.google.ai.edge.litert:litert-npu-runtime-google-tensor:2.5.0")
    testImplementation("junit:junit:4.13.2")
}



// DIAG temporario CI: causa exata da falha nas anotacoes (remover apos verde)
gradle.addListener(object : org.gradle.api.execution.TaskExecutionListener {
    override fun beforeExecute(task: org.gradle.api.Task) {}
    override fun afterExecute(task: org.gradle.api.Task, state: org.gradle.api.tasks.TaskState) {
        val f = state.failure
        if (f != null) {
            var e: Throwable? = f
            val msgs = mutableListOf<String>()
            while (e != null && msgs.size < 6) {
                msgs.add((e.javaClass.simpleName + ": " + (e.message ?: "")).replace("\n", " | ").take(300))
                e = e.cause
            }
            println("::error title=DIAG " + task.path + "::" + msgs.joinToString(" >> ").take(1400))
        }
    }
})
