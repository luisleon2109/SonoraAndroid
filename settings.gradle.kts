pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google(); mavenCentral()
        // Solo para NewPipeExtractor (y su dependencia nanojson)
        maven("https://jitpack.io") { content { includeGroupByRegex("com\\.github\\.(?i)teamnewpipe.*") } }
    }
}
rootProject.name = "Sonora"
include(":app")
