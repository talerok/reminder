plugins { alias(libs.plugins.kotlin.jvm) }

kotlin {
    jvmToolchain(17)
    explicitApi()
}

dependencies {
    implementation(project(":api"))
    implementation(project(":domain"))
    implementation(project(":ports"))
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
}
