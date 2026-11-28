plugins {
    id("strata.kmp.library")
    alias(libs.plugins.kotlinSerialization)
}

kotlin {
    android {
        namespace = "io.vanguard.strata.client.core.model"
    }

    sourceSets {
        commonMain.dependencies {
            api(project(":strata-contracts"))
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.kotlinx.datetime)
        }
    }
}
