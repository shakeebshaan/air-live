plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("app.cash.paparazzi")
}

android {
    namespace = "app.small.airlive"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.small.airlive"
        minSdk = 26
        targetSdk = 36
        versionCode = 14
        versionName = "4.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            // Signed with the debug key so anyone can build and install it; use your own key to distribute.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "/META-INF/*.version", "kotlin/**", "DebugProbesKt.bin")
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
        // the demo-clip frames (hundreds of full-screen renders in one run) need more than the default 512 MB
        unitTests.all { it.maxHeapSize = "2g" }
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.10.01")
    implementation(composeBom)
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    // 4.0 CLEAR: Material 3 components (navigation bar, switch, segmented buttons) and Material Symbols icons; R8 keeps only the icons used
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")
    implementation("androidx.health.connect:connect-client:1.1.0")
    // 3.0 C3: what the wearer is doing now (Activity Recognition Transition API, free; falls back to speed + motion without Play services)
    implementation("com.google.android.gms:play-services-location:21.3.0")
    // play services brings Fragment 1.1.0; the permission prompts (ActivityResult API) need 1.3.0 or newer (lint)
    implementation("androidx.fragment:fragment:1.8.9")
    // 3.4 M9: the frame meter (JankStats); M7: the app's own baseline profile installed on first start (a sideloaded APK gets no Play cloud profile)
    implementation("androidx.metrics:metrics-performance:1.0.0")
    implementation("androidx.profileinstaller:profileinstaller:1.4.0")

    testImplementation("junit:junit:4.13.2")
}
