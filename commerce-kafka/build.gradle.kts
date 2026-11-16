// The event logs on Kafka, with events written as Avro
plugins {
    id("commerce.kotlin")
    `java-test-fixtures`
}

dependencies {
    api(project(":commerce-messaging"))
    // Only this module sees Kafka, and Avro only through commerce-avro, so nothing else can depend
    // on the broker or the wire format
    implementation(project(":commerce-avro"))
    implementation(libs.kafka.clients)
    // Only for the sales report on Kafka Streams, which sits beside the one on the store to compare them
    implementation(libs.kafka.streams)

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
}
