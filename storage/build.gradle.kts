plugins {
    alias(libs.plugins.library)
    alias(libs.plugins.ksp)
}

android {
    namespace = "dev.reminder.storage"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig { minSdk = 31 }
    buildTypes.named("debug") {
        enableAndroidTestCoverage = providers.gradleProperty("coverage").isPresent
    }
    testCoverage { jacocoVersion = libs.versions.jacoco.get() }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

ksp { arg("room.schemaLocation", file("schemas").absolutePath) }

dependencies {
    implementation(project(":ports"))
    implementation(libs.room.runtime)
    ksp(libs.room.compiler)
}
