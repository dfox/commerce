// How events and stored state are written as Avro, which the log on Kafka and Kafka Streams' state topics
// share, from the IDL in src/main/avro, with each schema's history
plugins {
    id("commerce.kotlin")
    `java-test-fixtures`
}

val generateAvro = tasks.register<GenerateAvro>("generateAvro") {
    description = "Generates Java classes from the Avro IDL."
    source = layout.projectDirectory.dir("src/main/avro")
    output = layout.buildDirectory.dir("generated/sources/avro")
}

val generateTestFixturesAvro = tasks.register<GenerateAvro>("generateTestFixturesAvro") {
    description = "Generates Java classes from the test fixtures' Avro IDL."
    source = layout.projectDirectory.dir("src/testFixtures/avro")
    output = layout.buildDirectory.dir("generated/sources/avro-test-fixtures")
}

tasks.register<RecordAvroSchemas>("recordSchemas") {
    description = "Adds each schema in the Avro IDL to its history, which readers use to read older records."
    source = layout.projectDirectory.dir("src/main/avro")
    history = layout.projectDirectory.dir("src/main/resources/avro-history")
}

sourceSets.main {
    java.srcDir(generateAvro)
}

sourceSets.testFixtures {
    java.srcDir(generateTestFixturesAvro)
}

dependencies {
    // Mappings read and write the domain's events, and report what can't be read as messaging does
    api(project(":commerce-messaging"))
    // A mapping's records are Avro's, so whatever uses one sees Avro
    api(libs.avro)

    // The test message, as Avro, which the Kafka log's contract tests publish
    testFixturesApi(testFixtures(project(":commerce-messaging")))

    testImplementation(testFixtures(project(":commerce-core")))
    // SchemaHistoryTest reads the IDL, as recordSchemas does
    testImplementation(libs.avro.idl)
    // Checks that the tests have an example of every event in each family
    testImplementation(kotlin("reflect"))
}

dokka {
    dokkaSourceSets.configureEach {
        // Every declaration is documented, so one without KDoc fails the API docs
        reportUndocumented = true
    }
}
