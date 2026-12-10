// The messaging port that infrastructure publishes and consumes through, which a broker
// implements, and what runs on it whatever the broker: the topics, subscriptions, dead letters and
// the service log
plugins {
    id("commerce.kotlin")
    `java-test-fixtures`
}

dependencies {
    // Logs carry the domain's events, and report as services do
    api(project(":commerce-core"))
    // JsonMessages writes operations and log lines as JSON, and hands out its mapper and envelopes
    api(libs.jackson.module.kotlin)
    // TopicServiceLog says when it can't record something, since the operations topic is where it would go
    implementation(libs.slf4j.api)

    // The contract every log must meet, so a broker's log can be tested against the same rules
    // The suite is JUnit tests, as the test task runs them, so it needs the annotations as well as the asserts
    testFixturesImplementation(kotlin("test-junit5"))

    testImplementation(testFixtures(project(":commerce-core")))
    // OperationPayloadTest finds every case of each family, and every property of each case
    testImplementation(kotlin("reflect"))
}
