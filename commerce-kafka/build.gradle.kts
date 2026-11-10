// The event logs on Kafka, with events written as Avro and their schemas kept in Apicurio
plugins {
    id("commerce.kotlin")
}

val generateAvro = tasks.register<GenerateAvro>("generateAvro") {
    description = "Generates Java classes from the Avro IDL."
    source = layout.projectDirectory.dir("src/main/avro")
    output = layout.buildDirectory.dir("generated/sources/avro")
}

sourceSets.main {
    java.srcDir(generateAvro)
}

dependencies {
    api(project(":commerce-messaging"))
    // Only this module sees Avro, so nothing else can depend on the wire format
    implementation(libs.avro)

    testImplementation(testFixtures(project(":commerce-messaging")))
    testImplementation(testFixtures(project(":commerce-core")))
    // Checks that the tests have an example of every event in each family
    testImplementation(kotlin("reflect"))
}
