plugins {
    id("strata.kmp.library")
    alias(libs.plugins.kotlinSerialization)
}

kotlin {
    android {
        namespace = "io.vanguard.strata.client.core.telemetry"
    }

    sourceSets {
        commonMain.dependencies {
            implementation(project(":strata-contracts"))
            implementation(project(":strata-terminal-client:core-model"))
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.okio)
            implementation(libs.koin.core)
        }
    }
}
