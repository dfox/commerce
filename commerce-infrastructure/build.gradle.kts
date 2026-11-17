// The infrastructure that runs around the repositories: the subscriptions, the product search and
// periodic jobs
plugins {
    id("commerce.kotlin")
    `java-test-fixtures`
}

dependencies {
    api(project(":commerce-core"))
    // Subscriptions read the topics
    api(project(":commerce-messaging"))
    // The product search takes the index it keeps products in
    api(project(":commerce-search"))
    // JsonMessages writes operations and log lines as JSON
    implementation(libs.jackson.module.kotlin)
    // TopicServiceLog says when it can't record something, since the operations topic is where it would go
    implementation(libs.slf4j.api)
    // Each periodic job's runs are timed on a registry the node hands in
    api(libs.micrometer.core)

    // Tests run on Kafka, OpenSearch and an S3 store, as the application does, through TestServers. Only
    // the test fixtures see them, so the main code still sees only the ports.
    testFixturesApi(testFixtures(project(":commerce-messaging")))
    testFixturesImplementation(testFixtures(project(":commerce-kafka")))
    // Tests save through the aggregates' topology, run in-process, which their repositories come from
    testFixturesApi(project(":commerce-kafka"))
    testFixturesImplementation(project(":commerce-opensearch"))
    testFixturesImplementation(testFixtures(project(":commerce-opensearch")))
    testFixturesImplementation(project(":commerce-s3"))
    testFixturesImplementation(testFixtures(project(":commerce-s3")))

    testImplementation(testFixtures(project(":commerce-core")))
    // The fake payment processor's test cards, by name
    testImplementation(project(":commerce-fakepayments"))
    testImplementation(testFixtures(project(":commerce-messaging")))
}
