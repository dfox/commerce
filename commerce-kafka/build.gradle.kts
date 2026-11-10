// The event logs on Kafka, with events written as Avro
plugins {
    id("commerce.kotlin")
}

val generateAvro = tasks.register<GenerateAvro>("generateAvro") {
    description = "Generates Java classes from the Avro IDL."
    source = layout.projectDirectory.dir("src/main/avro")
    output = layout.buildDirectory.dir("generated/sources/avro")
}

val generateTestAvro = tasks.register<GenerateAvro>("generateTestAvro") {
    description = "Generates Java classes from the tests' Avro IDL."
    source = layout.projectDirectory.dir("src/test/avro")
    output = layout.buildDirectory.dir("generated/sources/avro-test")
}

tasks.register<RecordAvroSchemas>("recordSchemas") {
    description = "Adds each schema in the Avro IDL to its history, which readers use to read older records."
    source = layout.projectDirectory.dir("src/main/avro")
    history = layout.projectDirectory.dir("src/main/resources/avro-history")
}

sourceSets.main {
    java.srcDir(generateAvro)
}

sourceSets.test {
    java.srcDir(generateTestAvro)
}

dependencies {
    api(project(":commerce-messaging"))
    // Only this module sees Kafka and Avro, so nothing else can depend on the broker or the wire format
    implementation(libs.avro)
    implementation(libs.kafka.clients)

    testImplementation(testFixtures(project(":commerce-messaging")))
    testImplementation(testFixtures(project(":commerce-core")))
    // The log is tested against a real broker, in a container
    testImplementation(libs.testcontainers.kafka)
    // SchemaHistoryTest reads the IDL, as recordSchemas does
    testImplementation(libs.avro.idl)
    // Checks that the tests have an example of every event in each family
    testImplementation(kotlin("reflect"))
}
