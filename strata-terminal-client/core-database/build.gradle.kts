plugins {
    id("strata.kmp.library")
    alias(libs.plugins.kotlinSerialization)
    alias(libs.plugins.sqldelight)
}

kotlin {
    android {
        namespace = "io.vanguard.strata.client.core.database"
    }

    sourceSets {
        commonMain.dependencies {
            implementation(project(":strata-contracts"))
            implementation(project(":strata-terminal-client:core-model"))
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.kotlinx.datetime)
            implementation(libs.sqldelight.runtime)
            implementation(libs.sqldelight.coroutines)
            implementation(libs.koin.core)
        }
        androidMain.dependencies {
            implementation(libs.sqldelight.android)
        }
        jvmMain.dependencies {
            implementation(libs.sqldelight.jvm)
        }
    }
}

sqldelight {
    databases {
        create("StrataDatabase") {
            packageName.set("io.vanguard.strata.db")
        }
    }
}
