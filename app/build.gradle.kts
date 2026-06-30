plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.protobuf)
}

android {
    namespace = "com.kai.esphome"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.kai.esphome"
        // minSdk 23 (Android 6.0 Marshmallow) — broadest device support
        // including the older LG device. APIs above 23 are runtime-gated
        // via Build.VERSION.SDK_INT checks. Component-level gates
        // (e.g. CompanionService bound to @bool/companion_service_enabled
        // in AndroidManifest.xml) disable parts of the app that require
        // higher APIs on devices that can't run them.
        minSdk = 23
        targetSdk = 35
        // Bump versionCode on every release — the self-updater compares this
        // against latest.json's versionCode to decide whether to pull a build.
        versionCode = 54
        versionName = "1.2.20"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

protobuf {
    protoc {
        artifact = libs.protobuf.protoc.get().toString()
    }
    generateProtoTasks {
        all().forEach { task ->
            task.builtins {
                create("java") {
                    // Full protobuf runtime (not lite) — needed for proto2 extensions in api_options.proto
                }
            }
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons)

    implementation(libs.androidx.datastore)
    implementation(libs.protobuf.java)

    implementation(libs.media3.exoplayer)
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.datasource)
    implementation(libs.media3.ui)

    implementation(libs.kotlinx.coroutines)

    implementation(libs.security.crypto)

    implementation(libs.webrtc)
    implementation(libs.java.websocket)

    implementation(libs.okhttp)
    implementation(libs.onnxruntime.android)
}
