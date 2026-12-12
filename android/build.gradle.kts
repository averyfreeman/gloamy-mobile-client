plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}

tasks.register("printAndroidToolchain") {
    doLast {
        println("Owly Android toolchain: AGP ${libs.versions.agp.get()}, Kotlin ${libs.versions.kotlin.get()}, Gradle ${gradle.gradleVersion}, JDK ${System.getProperty("java.version")}")
    }
}
