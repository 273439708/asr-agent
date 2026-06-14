import java.io.FileInputStream
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// 从 local.properties 读取 server 地址（不入库）；缺省用模拟器回环地址 10.0.2.2
val serverBaseUrl: String = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) FileInputStream(f).use { load(it) }
}.getProperty("SERVER_BASE_URL") ?: "http://10.0.2.2:8000"

android {
    namespace = "com.example.asrdemo"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "com.example.asrdemo"
        minSdk = 24
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"

        buildConfigField("String", "SERVER_BASE_URL", "\"$serverBaseUrl\"")

        ndk {
            // Mi 11 Pro (Snapdragon 888) 为 arm64；只打这一个 ABI 以缩小 APK
            abiFilters += "arm64-v8a"
        }
    }

    buildTypes {
        release {
            optimization {
                enable = false
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // 模型文件较大，禁止 aapt 压缩 onnx，避免安装时解压开销
    androidResources {
        noCompress += listOf("onnx", "txt")
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)

    // sherpa-onnx 官方预编译 AAR（含 libsherpa-onnx-jni.so 与 Kotlin API）
    // 来源: https://github.com/k2-fsa/sherpa-onnx/releases/download/v1.13.2/sherpa-onnx-1.13.2.aar
    implementation(files("libs/sherpa-onnx-1.13.2.aar"))

    // server /chat 的 HTTP 调用（Phase 1 AgentApiClient）
    implementation(libs.okhttp)
}
