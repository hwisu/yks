pluginManagement {
    plugins {
        id("org.jetbrains.kotlin.jvm") version "2.4.21"
    }
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

val yksRepositoryUrl: String? = providers.gradleProperty("yksRepositoryUrl").orNull?.takeIf { it.isNotBlank() }
val githubActor: String? = providers.environmentVariable("GITHUB_ACTOR").orNull
val githubToken: String? = providers.environmentVariable("GITHUB_TOKEN").orNull

if (yksRepositoryUrl != null) {
    require(!githubActor.isNullOrBlank()) {
        "GITHUB_ACTOR is required when yksRepositoryUrl selects GitHub Packages."
    }
    require(!githubToken.isNullOrBlank()) {
        "GITHUB_TOKEN is required when yksRepositoryUrl selects GitHub Packages."
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        if (yksRepositoryUrl == null) {
            mavenLocal {
                content {
                    includeGroup("dev.yks")
                }
            }
        } else {
            maven {
                name = "YksPublishedRepository"
                url = uri(yksRepositoryUrl)
                credentials {
                    username = githubActor
                    password = githubToken
                }
                content {
                    includeGroup("dev.yks")
                }
            }
        }
        mavenCentral {
            content {
                excludeGroup("dev.yks")
            }
        }
    }
}

rootProject.name = "yks-consumer-smoke"
