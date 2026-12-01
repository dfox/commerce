// The search index on OpenSearch, which keeps read models' documents out of the application's
// memory, and lets every node search the same ones
plugins {
    id("commerce.kotlin")
    `java-test-fixtures`
}

dependencies {
    api(project(":commerce-search"))
    // OpenSearch is spoken to over its REST API with the JDK's own client, so each request is
    // plain to see, and Jackson writes and reads its JSON
    implementation(libs.jackson.module.kotlin)

    testImplementation(testFixtures(project(":commerce-search")))
    // The index is tested against a real server, in a container, which other modules' tests can use too
    testFixturesImplementation(libs.testcontainers)
}

dokka {
    dokkaSourceSets.configureEach {
        // Every declaration is documented, so one without KDoc fails the API docs
        reportUndocumented = true
    }
}
