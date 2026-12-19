pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositories { google(); mavenCentral() }
}
rootProject.name = "ReminderContracts"
include(":api", ":ports", ":domain", ":application", ":storage", ":platform:scheduler",
    ":platform:signal", ":platform:access", ":ui", ":widget", ":app")
