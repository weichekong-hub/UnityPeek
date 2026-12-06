plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dev.unitypeek"
    compileSdk = 34

    defaultConfig {
        applicationId = "dev.unitypeek"
        minSdk = 26
        targetSdk = 34
        versionCode = 4
        versionName = "1.4"
        vectorDrawables { useSupportLibrary = true }
    }

    signingConfigs {
        // 固定签名：CI 每次构建若用临时 debug keystore，覆盖安装会被系统拒绝
        create("unitypeek") {
            storeFile = file("keystore/debug.keystore")
            storePassword = "unitypeek"
            keyAlias = "unitypeek"
            keyPassword = "unitypeek"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("unitypeek")
        }
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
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
    }

    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.14"
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.6")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
    implementation("androidx.documentfile:documentfile:1.0.1")

    implementation(platform("androidx.compose:compose-bom:2024.09.03"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // 仅用于 Unity 的 LZMA 压缩块解码（裸 LZMA1 流）
    implementation("org.tukaani:xz:1.9")

    testImplementation("junit:junit:4.13.2")
}
