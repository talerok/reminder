plugins {
    alias(libs.plugins.android)
    alias(libs.plugins.compose)
}

android {
    namespace = "dev.reminder"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig {
        applicationId = "dev.reminder"
        minSdk = 31
        targetSdk = 37
        versionCode = 3
        versionName = "0.2.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildFeatures { compose = true }
    if (providers.gradleProperty("coverage").isPresent) {
        sourceSets.getByName("androidTest").kotlin.srcDir("src/coverageTest/java")
    }
    buildTypes.named("debug") {
        enableAndroidTestCoverage = providers.gradleProperty("coverage").isPresent
        if (providers.gradleProperty("coverage").isPresent) applicationIdSuffix = ".coverage"
    }
    testCoverage { jacocoVersion = libs.versions.jacoco.get() }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
}


dependencies {
    implementation(project(":api"))
    implementation(project(":ports"))
    implementation(project(":application"))
    implementation(project(":storage"))
    implementation(project(":platform:scheduler"))
    implementation(project(":platform:signal"))
    implementation(project(":platform:access"))
    implementation(project(":ui"))
    implementation(project(":widget"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material)
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.activity)
    implementation(libs.lifecycle.compose)
    implementation(libs.lifecycle.viewmodel)
    implementation(libs.coroutines.android)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.test)
    androidTestImplementation(libs.android.runner)
    androidTestImplementation(libs.android.junit)
}
