// The infrastructure: repositories that save to topics, the subscriptions and translators, the
// cluster's requests between nodes, the fake payment processor, periodic jobs and the sales read model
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
    // Nodes send each other events and stock changes as the same Avro the topics use
    implementation(project(":commerce-avro"))
    // The fake payment processor's rules, which the processor on Kafka Streams follows too
    implementation(project(":commerce-fakepayments"))
    // Other nodes reach this one's requests through a Ktor route
    api(ktorLibs.server.core)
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
    testImplementation(testFixtures(project(":commerce-messaging")))
    // HttpNodeTransportTest sends requests to a real server
    testImplementation(ktorLibs.server.netty)
    // OwnerForwardingTest's servers read a request's body again after the plugin has, as main's do
    testImplementation(ktorLibs.server.doubleReceive)
}
