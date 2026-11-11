// The store on Redis, which keeps repositories' copies of their topics out of the application's
// memory and across restarts
plugins {
    id("commerce.kotlin")
    `java-test-fixtures`
}

dependencies {
    api(project(":commerce-store"))
    // Only this module sees Redis, so nothing else can depend on the server or how values are kept
    implementation(libs.lettuce)

    testImplementation(testFixtures(project(":commerce-store")))
    // The store is tested against a real server, in a container, which other modules' tests can use too
    testFixturesImplementation(libs.testcontainers)
}
