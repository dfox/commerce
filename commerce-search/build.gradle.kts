// The search index port that read models are searched through, which a server such as OpenSearch
// implements
plugins {
    id("commerce.kotlin")
    `java-test-fixtures`
}

dependencies {
    // Only coroutines: an index holds whatever documents it's given, and knows nothing of the domain
    api(libs.kotlinx.coroutines.core)

    // The contract every index must meet, so a server's index can be tested against the same rules
    testFixturesImplementation(kotlin("test-junit5"))
    testFixturesImplementation(libs.kotlinx.coroutines.core)
}

dokka {
    dokkaSourceSets.configureEach {
        // Every declaration is documented, so one without KDoc fails the API docs
        reportUndocumented = true
    }
}
