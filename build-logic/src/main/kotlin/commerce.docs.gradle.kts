// Gathers every module's API docs into one site, to browse locally
plugins {
    id("org.jetbrains.dokka")
}

dokka {
    moduleName = "Commerce"
    dokkaPublications.configureEach {
        failOnWarning = true
    }
}
