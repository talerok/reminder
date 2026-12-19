plugins {
    alias(libs.plugins.library)
}

android {
    namespace = "dev.reminder.platform.signal"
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

dependencies {
    implementation(project(":ports"))
    implementation(libs.coroutines.android)
}
