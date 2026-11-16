pluginManagement {
    // The convention that every module applies
    includeBuild("build-logic")
    repositories {
        gradlePluginPortal()
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
        ivy {
            name = "Node.js"
            setUrl("https://nodejs.org/dist/")
            patternLayout {
                artifact("v[revision]/[artifact](-v[revision]-[classifier]).[ext]")
            }
            metadataSources {
                artifact()
            }
            content {
                includeModule("org.nodejs", "node")
            }
        }
    }
    versionCatalogs {
        create("ktorLibs").from("io.ktor:ktor-version-catalog:3.6.1")
    }
}

rootProject.name = "commerce"

// Each module can only use the modules it declares, so these are the layers, lowest first
include(
    "commerce-validation",
    "commerce-core",
    "commerce-messaging",
    "commerce-avro",
    "commerce-fakepayments",
    "commerce-kafka",
    "commerce-store",
    "commerce-redis",
    "commerce-search",
    "commerce-opensearch",
    "commerce-infrastructure",
    "commerce-http",
    "commerce-shoppers",
    "commerce-app"
)

