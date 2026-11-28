import com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryExtension
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.kotlin.dsl.getByType

plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("com.android.kotlin.multiplatform.library")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
    id("strata.detekt")
}

val libs = extensions.getByType<VersionCatalogsExtension>().named("libs")

kotlin {
    jvmToolchain(21)
    jvm("desktop")
    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }

    extensions.configure<KotlinMultiplatformAndroidLibraryExtension> {
        compileSdk = providers.gradleProperty("strata.android.compileSdk").get().toInt()
        minSdk = providers.gradleProperty("strata.android.minSdk").get().toInt()
        withHostTestBuilder {}.configure {}
    }

    sourceSets.commonMain.dependencies {
        implementation(libs.findLibrary("compose-runtime").get())
        implementation(libs.findLibrary("compose-foundation").get())
        implementation(libs.findLibrary("compose-ui").get())
        implementation(libs.findLibrary("compose-material3").get())
        implementation(libs.findLibrary("kotlinx-coroutines-core").get())
    }

    sourceSets.commonTest.dependencies {
        implementation(kotlin("test"))
        implementation(libs.findLibrary("kotlinx-coroutines-test").get())
        implementation(libs.findLibrary("turbine").get())
    }
}
