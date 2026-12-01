// The fake payment processor's rules: how it answers each call, from what it has recorded, which
// the processor on Kafka Streams follows
plugins {
    id("commerce.kotlin")
}

dependencies {
    api(project(":commerce-core"))
    // A call and its answer are what nodes send each other, so they're written as Avro
    api(project(":commerce-avro"))
}

dokka {
    dokkaSourceSets.configureEach {
        // Every declaration is documented, so one without KDoc fails the API docs
        reportUndocumented = true
    }
}
