import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.xrkeyboard"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.xrkeyboard"
        minSdk = 30
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        val targetAbi = project.findProperty("targetAbi") as String?
        if (!targetAbi.isNullOrBlank()) {
            ndk {
                abiFilters.addAll(targetAbi.split(",").map { it.trim() }.filter { it.isNotEmpty() })
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    testOptions {
        unitTests {
            isReturnDefaultValues = true
            all { test ->
                test.useJUnitPlatform()
            }
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.05.00")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.10.0")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    // Jetpack XR SDK
    implementation("androidx.xr.compose:compose:1.0.0-rc02")
    implementation("androidx.xr.arcore:arcore:1.0.0")
    implementation("androidx.xr.runtime:runtime:1.0.0")
    implementation("androidx.xr.scenecore:scenecore:1.0.1")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // Compact quantized neural context predictor runtime (Android AAR + Desktop JVM test runtime)
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.22.0")

    testImplementation("com.microsoft.onnxruntime:onnxruntime:1.22.0")
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5:2.2.20")
    testImplementation("io.mockk:mockk:1.13.13")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    testImplementation("androidx.xr.runtime:runtime-testing:1.0.0") {
        exclude(group = "org.robolectric")
        exclude(group = "com.google.truth")
        exclude(group = "org.mockito.kotlin")
        exclude(group = "org.mockito")
        exclude(group = "org.bouncycastle")
        exclude(group = "com.google.guava")
    }
    testImplementation("androidx.xr.arcore:arcore-testing:1.0.0") {
        exclude(group = "org.robolectric")
        exclude(group = "com.google.truth")
        exclude(group = "org.mockito.kotlin")
        exclude(group = "org.mockito")
        exclude(group = "org.bouncycastle")
        exclude(group = "com.google.guava")
    }
    testImplementation("androidx.xr.scenecore:scenecore-testing:1.0.1") {
        exclude(group = "org.robolectric")
        exclude(group = "com.google.truth")
        exclude(group = "org.mockito.kotlin")
        exclude(group = "org.mockito")
        exclude(group = "org.bouncycastle")
        exclude(group = "com.google.guava")
    }

    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:core-ktx:1.6.1")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
}

configurations.matching { it.name.endsWith("UnitTestRuntimeClasspath") || it.name.endsWith("UnitTestCompileClasspath") }.configureEach {
    exclude(group = "com.microsoft.onnxruntime", module = "onnxruntime-android")
}
