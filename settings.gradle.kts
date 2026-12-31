pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "Snooplog"
include(":app")
// Uplink in-app updates: own copy of Daniel's shared module (Torque watch copy, with the Wear OS options)
include(":uplink")
