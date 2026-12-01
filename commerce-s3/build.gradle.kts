// Photos' files on an S3-compatible object store, such as SeaweedFS, which keeps them out of the
// topics and lets every node serve the same ones
plugins {
    id("commerce.kotlin")
    `java-test-fixtures`
}

dependencies {
    // The store is spoken to over S3's REST API with the JDK's own client, and its requests are
    // signed with the JDK's own crypto, so each request is plain to see
    api(project(":commerce-core"))

    // The store is tested against a real server, in a container, which other modules' tests can use too
    testFixturesImplementation(libs.testcontainers)
}

dokka {
    dokkaSourceSets.configureEach {
        // Every declaration is documented, so one without KDoc fails the API docs
        reportUndocumented = true
    }
}
