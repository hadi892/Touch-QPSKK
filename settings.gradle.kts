pluginManagement {
    repositories {
        google()
        // Google-hosted Maven Central mirror avoids transient Maven Central HTTP 429 responses in CI.
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        // Prefer the mirror for Maven Central artifacts when the primary endpoint is rate-limited.
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
    }
}
rootProject.name = "TouchQPSK"
include(":app")
