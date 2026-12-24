pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "Yomu"

include(":app")
include(":comic")

// Each of these is a folder of plain Kotlin with its own tests. It joins the build once it is there.
for (part in listOf("source-api", "engine", "sources")) {
    if (file("$part/build.gradle.kts").exists()) include(":$part")
}
