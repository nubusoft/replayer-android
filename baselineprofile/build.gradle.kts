// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
plugins {
    alias(libs.plugins.android.test)
    alias(libs.plugins.androidx.baselineprofile)
}

android {
    namespace = "com.nubusoft.replayer.baselineprofile"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        minSdk = 29
        targetSdk = 37
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // As app/build.gradle.kts: a perf build is Replayer dev.
        val perf = providers.gradleProperty("replayer.perf").orNull == "true"
        buildConfigField("String", "APP_ID", if (perf) "\"com.nubusoft.replayer.dev\"" else "\"com.nubusoft.replayer\"")
    }

    buildFeatures.buildConfig = true

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    targetProjectPath = ":app"
}

// The generator runs on a connected device (the phone emulator); regenerate with
// ./gradlew :app:generateBaselineProfile -Preplayer.perf=true (see docs/baseline-profile.md).
baselineProfile {
    useConnectedDevices = true
}

dependencies {
    implementation(libs.androidx.benchmark.macro)
    implementation(libs.androidx.uiautomator)
    implementation(libs.junit)
}
