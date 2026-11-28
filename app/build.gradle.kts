plugins {
    alias(libs.plugins.androidApplication)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.detekt)
}

android {
    namespace = "io.vanguard.strata.android"
    compileSdk = providers.gradleProperty("strata.android.compileSdk").get().toInt()

    defaultConfig {
        applicationId = "io.vanguard.strata.android"
        minSdk = providers.gradleProperty("strata.android.minSdk").get().toInt()
        targetSdk = providers.gradleProperty("strata.android.targetSdk").get().toInt()
        versionCode = 1
        versionName = "1.0.0"
    }

    signingConfigs {
        create("debugConfig") {
            storeFile = file("${rootDir}/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debugConfig")
        }
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
    }
}

kotlin {
    jvmToolchain(21)
}

detekt {
    buildUponDefaultConfig = true
    parallel = true
    config.setFrom(rootProject.files("config/detekt/detekt.yml"))
}

dependencies {
    implementation(project(":strata-contracts"))
    implementation(project(":strata-terminal-client:core-model"))
    implementation(project(":strata-terminal-client:core-database"))
    implementation(project(":strata-terminal-client:core-network"))
    implementation(project(":strata-terminal-client:core-sync"))
    implementation(project(":strata-terminal-client:core-telemetry"))
    implementation(project(":strata-terminal-client:core-designsystem"))
    implementation(project(":strata-terminal-client:composeApp"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.koin.core)
    implementation(libs.koin.android)
    implementation(libs.okio)
}
