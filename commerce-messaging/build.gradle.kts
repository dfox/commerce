// The messaging port that infrastructure publishes and consumes through, which a broker
// implements, and a log in memory for tests and for running without a broker
plugins {
    id("commerce.kotlin")
    `java-test-fixtures`
}

dependencies {
    // Logs carry the domain's events, and report as services do
    api(project(":commerce-core"))

    // The contract every log must meet, so a broker's log can be tested against the same rules
    // The suite is JUnit tests, as the test task runs them, so it needs the annotations as well as the asserts
    testFixturesImplementation(kotlin("test-junit5"))

    testImplementation(testFixtures(project(":commerce-core")))
}
