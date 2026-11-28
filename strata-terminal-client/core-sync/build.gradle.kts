plugins {
    id("strata.kmp.library")
    alias(libs.plugins.kotlinSerialization)
}

kotlin {
    android {
        namespace = "io.vanguard.strata.client.core.sync"
    }

    sourceSets {
        commonMain.dependencies {
            implementation(project(":strata-contracts"))
            implementation(project(":strata-terminal-client:core-model"))
            implementation(project(":strata-terminal-client:core-database"))
            implementation(project(":strata-terminal-client:core-network"))
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.okio)
            implementation(libs.koin.core)
        }
        commonTest.dependencies {
            implementation(libs.ktor.client.mock)
        }
        jvmTest.dependencies {
            implementation(libs.sqldelight.jvm)
        }
    }
}
