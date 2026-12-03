// The infrastructure that runs around the repositories: the product search, the index of records
// and periodic jobs. Its tests use mocks of the ports, since only the modules that implement them
// test on the servers
plugins {
    id("commerce.kotlin")
}

dependencies {
    api(project(":commerce-core"))
    // The product search is kept up by a subscription
    api(project(":commerce-messaging"))
    // The product search and the records take the indexes they keep things in
    api(project(":commerce-search"))
    // Each periodic job's runs are timed on a registry the node hands in
    api(libs.micrometer.core)

    testImplementation(testFixtures(project(":commerce-core")))
}
