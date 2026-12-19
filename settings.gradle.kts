pluginManagement {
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
rootProject.name = "Reminder"
include(":api", ":ports", ":domain", ":application", ":storage", ":platform:scheduler", ":platform:signal", ":platform:access", ":ui", ":widget", ":app")
