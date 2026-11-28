import com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryExtension
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.kotlin.dsl.getByType
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension

plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("com.android.kotlin.multiplatform.library")
    id("strata.detekt")
}

val libs = extensions.getByType<VersionCatalogsExtension>().named("libs")

kotlin {
    jvmToolchain(21)
    jvm()
    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }

    extensions.configure<KotlinMultiplatformAndroidLibraryExtension> {
        compileSdk = providers.gradleProperty("strata.android.compileSdk").get().toInt()
        minSdk = providers.gradleProperty("strata.android.minSdk").get().toInt()
        withHostTestBuilder {}.configure {}
    }

    sourceSets.commonTest.dependencies {
        implementation(kotlin("test"))
        implementation(libs.findLibrary("kotlinx-coroutines-test").get())
        implementation(libs.findLibrary("turbine").get())
    }
}
