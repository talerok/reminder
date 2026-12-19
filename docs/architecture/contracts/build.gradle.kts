import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

plugins {
    base
    kotlin("jvm") version "2.3.21" apply false
}

// Standalone JVM contract model. Project dependencies are deliberately non-transitive at compile time.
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
check(subprojects.map { it.path }.toSet() == allowed.keys + ":platform")

configure(allowed.keys.map { project(it) }) {
    apply(plugin = "org.jetbrains.kotlin.jvm")
    extensions.configure<KotlinJvmProjectExtension> {
        jvmToolchain(17)
        explicitApi()
        compilerOptions.allWarningsAsErrors.set(true)
        sourceSets.named("main") {
            kotlin.setSrcDirs(listOf(projectDir))
            kotlin.include("*.kt")
        }
    }
    dependencies {
        if (path == ":api" || path == ":ports") {
            add("api", "org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
        }
        allowed.getValue(path).forEach { add("implementation", project(it)) }
    }
    val actual = configurations.named("compileClasspath").get().incoming.resolutionResult
    val expected = allowed.getValue(path)
    val checkBoundary = tasks.register("checkBoundary") {
        val module = project.path
        val direct = actual.rootComponent.map { root ->
            root.dependencies.filterIsInstance<ResolvedDependencyResult>()
                .mapNotNull { (it.selected.id as? ProjectComponentIdentifier)?.projectPath }
                .toSet()
        }
        val edges = providers.provider {
            actual.allComponents.mapNotNull { (it.id as? ProjectComponentIdentifier)?.projectPath }
                .filterNot { it == module }.toSet()
        }
        inputs.property("edges", edges)
        inputs.property("direct", direct)
        doLast {
            check(direct.get() == expected) { "Unexpected direct dependencies for $module: ${direct.get()}" }
            check(edges.get() == expected) { "Unexpected compile classpath for $module: ${edges.get()}" }
            logger.lifecycle("Boundary OK $module")
        }
    }
    tasks.named("check") { dependsOn(checkBoundary, "compileKotlin") }
}
tasks.named("check") { dependsOn(allowed.keys.map { "$it:check" }) }
