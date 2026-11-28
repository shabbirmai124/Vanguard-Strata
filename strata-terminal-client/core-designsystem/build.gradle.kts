plugins {
    id("strata.compose.feature")
}

kotlin {
    android {
        namespace = "io.vanguard.strata.client.core.designsystem"
    }

    sourceSets {
        commonMain.dependencies {
            implementation(project(":strata-contracts"))
            implementation(project(":strata-terminal-client:core-model"))
        }
    }
}
