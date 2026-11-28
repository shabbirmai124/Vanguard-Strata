pluginManagement {
    includeBuild("build-logic")
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "vanguard-strata"

include(":strata-contracts")
include(":strata-engine-server")
include(":strata-terminal-client")
include(":strata-terminal-client:core-model")
include(":strata-terminal-client:core-database")
include(":strata-terminal-client:core-network")
include(":strata-terminal-client:core-sync")
include(":strata-terminal-client:core-telemetry")
include(":strata-terminal-client:core-designsystem")
include(":strata-terminal-client:composeApp")
include(":strata-android-app")
