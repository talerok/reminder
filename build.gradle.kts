import org.gradle.testing.jacoco.tasks.JacocoReport

plugins {
    jacoco
    alias(libs.plugins.library) apply false
    alias(libs.plugins.android) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.compose) apply false
    alias(libs.plugins.ksp) apply false
}

val allowed = mapOf(
    ":domain" to emptySet(),
    ":api" to emptySet(),
    ":ports" to emptySet(),
    ":application" to setOf(":api", ":domain", ":ports"),
    ":storage" to setOf(":ports"),
    ":platform:scheduler" to setOf(":ports"),
    ":platform:signal" to setOf(":ports"),
    ":platform:access" to setOf(":ports"),
    ":ui" to setOf(":api"),
    ":widget" to setOf(":api"),
    ":app" to setOf(":api", ":ports", ":application", ":storage",
        ":platform:scheduler", ":platform:signal", ":platform:access", ":ui", ":widget"),
)

val verifyArchitecture by tasks.registering
check(subprojects.map { it.path }.toSet() == allowed.keys + ":platform")
configure(allowed.keys.map { project(it) }) {
    val module = path
    val expected = allowed.getValue(module)
    val verifyModule = tasks.register("verifyModule") {
        doLast {
            val configurationsToCheck = configurations.filter {
                it.isCanBeResolved && it.name in setOf("compileClasspath", "debugCompileClasspath", "releaseCompileClasspath")
            }
            check(configurationsToCheck.isNotEmpty())
            configurationsToCheck.forEach { configuration ->
                val result = configuration.incoming.resolutionResult
                val direct = result.root.dependencies.filterIsInstance<ResolvedDependencyResult>()
                    .mapNotNull { (it.selected.id as? ProjectComponentIdentifier)?.projectPath }.toSet()
                val visible = result.allComponents.mapNotNull { (it.id as? ProjectComponentIdentifier)?.projectPath }
                    .filterNot { it == module }.toSet()
                check(direct == expected && visible == expected) {
                    "$module: expected $expected, direct $direct, visible $visible"
                }
            }
        }
    }
    rootProject.tasks.named("verifyArchitecture") { dependsOn(verifyModule) }
    tasks.matching { it.name == "check" }.configureEach { dependsOn(verifyModule) }
}

jacoco { toolVersion = libs.versions.jacoco.get() }
val jvmModules = setOf(":domain", ":application", ":api", ":ports")
val jacocoVersion = libs.versions.jacoco.get()
configure(jvmModules.map { project(it) }) {
    apply(plugin = "jacoco")
    extensions.configure<JacocoPluginExtension> { toolVersion = jacocoVersion }
}

// Use the original Kotlin classes, before dexing and offline Android instrumentation.
// Keep every hand-written class, including the entry points and adapters.
tasks.register<JacocoReport>("reminderCoverage") {
    group = "verification"
    description = "Combine JVM, UI unit and emulator coverage (-Pcoverage)."
    dependsOn(":domain:test", ":application:test", ":ui:testDebugUnitTest")
    val coverageEnabled = providers.gradleProperty("coverage").isPresent
    if (coverageEnabled) dependsOn(":app:connectedDebugAndroidTest")
    val output = layout.buildDirectory.dir("reports/reminder")
    reports {
        html.required.set(true)
        html.outputLocation.set(output.map { it.dir("html") })
        xml.required.set(true)
        xml.outputLocation.set(output.map { it.file("coverage.xml") })
    }
    for (name in allowed.keys) {
        val dir = project(name).layout.projectDirectory
        sourceDirectories.from(dir.dir("src/main/java"), dir.dir("src/main/kotlin"))
        val classes = if (name in jvmModules) "build/classes/kotlin/main"
            else "build/intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes"
        classDirectories.from(dir.dir(classes).asFileTree.matching {
            include("dev/reminder/**/*.class")
            // Room generates DAO and database implementations next to Kotlin sources.
            if (name == ":storage") exclude("**/*Dao_Impl*.class", "**/*Db_Impl*.class")
        })
        if (name in jvmModules || coverageEnabled) {
            executionData.from(dir.dir("build").asFileTree.matching {
                include("jacoco/test.exec", "outputs/unit_test_code_coverage/debugUnitTest/**/*.exec",
                    "outputs/code_coverage/debugAndroidTest/connected/**/*.ec")
            })
        }
    }
    doFirst {
        check(coverageEnabled) { "Run ./gradlew -Pcoverage reminderCoverage on an isolated emulator" }
        check(executionData.files.any { it.extension == "ec" }) { "Missing emulator coverage data" }
        check(executionData.files.count { it.extension == "exec" } >= 3) { "Missing JVM coverage data" }
    }
}
