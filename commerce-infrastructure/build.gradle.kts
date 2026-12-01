// The infrastructure that runs around the repositories: the product search and periodic jobs. Its
// tests use mocks of the ports, since only the modules that implement them test on the servers
plugins {
    id("commerce.kotlin")
}

dependencies {
    api(project(":commerce-core"))
    // The product search is kept up by a subscription
    api(project(":commerce-messaging"))
    // The product search takes the index it keeps products in
    api(project(":commerce-search"))
    // Each periodic job's runs are timed on a registry the node hands in
    api(libs.micrometer.core)

    testImplementation(testFixtures(project(":commerce-core")))
}

dokka {
    dokkaSourceSets.configureEach {
        // Every declaration is documented, so one without KDoc fails the API docs
        reportUndocumented = true
    }
}
