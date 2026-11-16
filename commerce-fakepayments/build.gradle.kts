// The fake payment processor's rules: how it answers each call, from what it has recorded, which
// the processor on the store and the one on Kafka Streams both follow
plugins {
    id("commerce.kotlin")
}

dependencies {
    api(project(":commerce-core"))
    // A call and its answer are what nodes send each other, so they're written as Avro
    api(project(":commerce-avro"))
}
