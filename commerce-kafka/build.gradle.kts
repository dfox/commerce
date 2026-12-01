// The event logs on Kafka, and the aggregates, the fake payment processor's calls and the sales
// report on Kafka Streams
plugins {
    id("commerce.kotlin")
    `java-test-fixtures`
}

dependencies {
    api(project(":commerce-messaging"))
    // Only this module sees Kafka, and Avro only through commerce-avro, so nothing else can depend
    // on the broker or the wire format
    implementation(project(":commerce-avro"))
    // The fake payment processor's rules, which its calls on Kafka Streams follow
    implementation(project(":commerce-fakepayments"))
    implementation(libs.kafka.clients)
    // The aggregates' saves, and the sales report, run as topologies on Kafka Streams
    implementation(libs.kafka.streams)
    // Saves, payment calls and the Kafka clients are measured on a registry the node hands in
    api(libs.micrometer.core)

    testImplementation(testFixtures(project(":commerce-messaging")))
    testImplementation(testFixtures(project(":commerce-avro")))
    testImplementation(testFixtures(project(":commerce-core")))
    // Runs the sales report's topology without a broker
    testImplementation(libs.kafka.streams.test.utils)
    // The log is tested against a real broker, in a container, which other modules' tests can use too
    testFixturesImplementation(libs.testcontainers.kafka)
    // Other modules' tests open logs of the application's topics, and of test messages, through TestLogs
    testFixturesApi(testFixtures(project(":commerce-messaging")))
    testFixturesImplementation(project(":commerce-avro"))
    testFixturesImplementation(testFixtures(project(":commerce-avro")))
    // Other modules' tests save through the aggregates' topology, run in-process, as TestLogs.aggregates runs it
    testFixturesImplementation(libs.kafka.clients)
    testFixturesImplementation(libs.kafka.streams)
    testFixturesImplementation(libs.kafka.streams.test.utils)
    // Other modules' tests pay with the fake processor's test cards, by name
    testFixturesImplementation(project(":commerce-fakepayments"))
}

dokka {
    dokkaSourceSets.configureEach {
        // Every declaration is documented, so one without KDoc fails the API docs
        reportUndocumented = true
    }
}
