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
        // RootEncoder (invio RTMP a Twitch per la diretta dal telefono)
        maven("https://jitpack.io")
    }
}
rootProject.name = "PrimeBroadcaster"
include(":app")
