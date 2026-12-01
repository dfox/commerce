// Gathers every module's API docs into one site, which the Docs workflow publishes to GitHub Pages
plugins {
    id("org.jetbrains.dokka")
}

dokka {
    moduleName = "Commerce"
    dokkaPublications.configureEach {
        failOnWarning = true
    }
}
