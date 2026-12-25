pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral { content { excludeModule("org.robolectric", "nativeruntime-dist-compat") } }
        // Google's mirror of Maven Central, for one large test library that Central often rate-limits.
        maven("https://maven-central.storage-download.googleapis.com/maven2/") { content { includeModule("org.robolectric", "nativeruntime-dist-compat") } }
        maven("https://jitpack.io") { content { includeGroupByRegex("com\\.github\\.MuntashirAkon.*") } }
    }
}
rootProject.name = "Si"
include(":app")
