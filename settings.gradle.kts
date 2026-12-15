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
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        exclusiveContent {
            forRepository { maven { url = uri("../pyrite/build/repository") } }
            filter { includeModule("jp.linkserver", "pyrite") }
        }
        maven {
            url = uri("https://jitpack.io")
            content { includeModule("com.github.Link2011-Act2", "Pyrite") }
        }
    }
}

rootProject.name = "Goldy"
include(":app")

include(":gold")

include(":elief")
