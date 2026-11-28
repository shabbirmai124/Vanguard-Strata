plugins {
    id("strata.compose.feature")
}

kotlin {
    android {
        namespace = "io.vanguard.strata.client.composeapp"
    }

    sourceSets {
        commonMain.dependencies {
            implementation(project(":strata-contracts"))
            implementation(project(":strata-terminal-client:core-model"))
            implementation(project(":strata-terminal-client:core-database"))
            implementation(project(":strata-terminal-client:core-network"))
            implementation(project(":strata-terminal-client:core-sync"))
            implementation(project(":strata-terminal-client:core-telemetry"))
            implementation(project(":strata-terminal-client:core-designsystem"))
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.kotlinx.datetime)
            implementation(libs.koin.core)
            implementation(libs.okio)
        }
        val desktopMain by getting {
            dependencies {
                implementation(compose.desktop.currentOs)
                implementation(libs.kotlinx.coroutines.swing)
            }
        }
        val desktopTest by getting {
            dependencies {
                implementation(libs.ktor.client.mock)
                implementation(libs.sqldelight.jvm)
            }
        }
    }
}

compose.desktop {
    application {
        mainClass = "io.vanguard.strata.desktop.MainKt"
        nativeDistributions {
            packageName = "VanguardStrataCommandCenter"
            packageVersion = "1.0.0"
        }
    }
}
