// The infrastructure that runs around the repositories: the subscriptions, the product search and
// periodic jobs
plugins {
    id("commerce.kotlin")
    `java-test-fixtures`
}

dependencies {
    api(project(":commerce-core"))
    // Repositories take the topics they save to and the store they keep their copy in
    api(project(":commerce-messaging"))
    api(project(":commerce-store"))
    // The product search takes the index it keeps products in
    api(project(":commerce-search"))
    // JsonMessages writes operations and log lines as JSON
    implementation(libs.jackson.module.kotlin)
    // TopicServiceLog says when it can't record something, since the operations topic is where it would go
    implementation(libs.slf4j.api)

    // Tests run on Kafka, Redis and OpenSearch, as the application does, through TestServers. Only
    // the test fixtures see them, so the main code still sees only the ports.
    testFixturesApi(testFixtures(project(":commerce-messaging")))
    testFixturesImplementation(testFixtures(project(":commerce-kafka")))
    // Tests save through the aggregates' topology, run in-process, which their repositories come from
    testFixturesApi(project(":commerce-kafka"))
    testFixturesImplementation(project(":commerce-redis"))
    testFixturesImplementation(testFixtures(project(":commerce-redis")))
    testFixturesImplementation(project(":commerce-opensearch"))
    testFixturesImplementation(testFixtures(project(":commerce-opensearch")))

    testImplementation(testFixtures(project(":commerce-core")))
    // The fake payment processor's test cards, by name
    testImplementation(project(":commerce-fakepayments"))
    testImplementation(testFixtures(project(":commerce-messaging")))
}
