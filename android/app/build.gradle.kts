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
        versionCode = 40
        versionName = "6.0.0"
        // 4.14 Z3: true in every build that may go online; the zero-network build below sets it false
        buildConfigField("boolean", "NET", "true")
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Signed with the debug key so anyone can build and install it; use your own key to distribute.
            signingConfig = signingConfigs.getByName("debug")
        }
        // 4.14 Z3: the zero-network build, a second download with no INTERNET permission at all (src/offline/AndroidManifest.xml
        // removes it, the libraries' too); maps, weather, AI insights and every other online part are absent in it
        // (BuildConfig.NET = false). Same app id and signing key, so it installs over the normal build and keeps the data.
        create("offline") {
            initWith(getByName("release"))
            buildConfigField("boolean", "NET", "false")
            versionNameSuffix = "-offline"
            matchingFallbacks += listOf("release")
        }
    }

    buildFeatures { compose = true; buildConfig = true }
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
    // 4.1 L2 band buzz: the Golden Gate Kotlin bindings (Apache-2.0, kept in com/fitbit/goldengate/bindings) use RxJava 2 (their Timber calls go to the no-op timber/log/Timber.kt)
    implementation("io.reactivex.rxjava2:rxjava:2.2.21")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")
    implementation("androidx.health.connect:connect-client:1.1.0")
    // 3.0 C3: what the wearer is doing now (Activity Recognition Transition API, free; falls back to speed + motion without Play services)
    implementation("com.google.android.gms:play-services-location:21.3.0")
    // play services brings Fragment 1.1.0; the permission prompts (ActivityResult API) need 1.3.0 or newer (lint)
    implementation("androidx.fragment:fragment:1.8.9")
    // 3.4 M9: the frame meter (JankStats); M7: the app's own baseline profile installed on first start (a sideloaded APK gets no Play cloud profile)
    implementation("androidx.metrics:metrics-performance:1.0.0")
    implementation("androidx.profileinstaller:profileinstaller:1.4.0")
    // 4.10 D24 offline map pack: Mapsforge (LGPL-3.0) reads one region file and draws its tiles on the phone; it brings its
    // map reader and androidsvg 1.4 (Apache-2.0, the theme's symbols). Jars before R8: map-android 95 KB, map 387 KB, core
    // 76 KB, map-reader 34 KB, themes 220 KB (the default theme and its patterns), androidsvg 219 KB.
    implementation("org.mapsforge:mapsforge-map-android:0.25.0")
    implementation("org.mapsforge:mapsforge-themes:0.25.0")

    testImplementation("junit:junit:4.13.2")
}
