pluginManagement {
    repositories {
        google()
        // Дзеркало Google: сам Maven Central часом відмовляє GitHub через надто часті запити
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        // Дзеркало Google: сам Maven Central часом відмовляє GitHub через надто часті запити
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
    }
}
rootProject.name = "ContinuityBridge"
include(":app")