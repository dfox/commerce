// The store port that repositories keep their copy of the topics in, which a server such as Redis
// implements, and a store in memory for tests and for running without one
plugins {
    id("commerce.kotlin")
    `java-test-fixtures`
}

dependencies {
    // Only coroutines: a store holds whatever values it's given, and knows nothing of the domain
    api(libs.kotlinx.coroutines.core)

    // The contract every store must meet, so a server's store can be tested against the same rules
    testFixturesImplementation(kotlin("test-junit5"))
    testFixturesImplementation(libs.kotlinx.coroutines.core)
}
