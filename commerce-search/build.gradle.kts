// The search index port that read models are searched through, which a server such as OpenSearch
// implements, and an index in memory for tests and for running without one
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
