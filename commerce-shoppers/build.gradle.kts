// Simulated shoppers, and an admin, who use the shop over HTTP, to show it at work and to load it
plugins {
    id("commerce.kotlin")
    application
}

application {
    mainClass = "io.dfox.commerce.shoppers.MainKt"
}

dependencies {
    // The server's own wire types, so that what the shoppers send and read can't drift from it
    implementation(project(":commerce-http"))
    implementation(ktorLibs.client.core)
    // The JDK's client keeps connections open between requests, where CIO opens one for each
    // unless it pipelines, and a Mac runs out of ports for them at a few hundred requests a second
    implementation(ktorLibs.client.java)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlin.result)
    // Lets a run stop at the first refusal while its steps suspend, which plain binding can't
    implementation(libs.kotlin.result.coroutines)
    implementation(libs.jackson.module.kotlin)
    // Ktor's client logs through SLF4J, and the script reports what matters itself
    runtimeOnly(libs.slf4j.nop)
}

dokka {
    dokkaSourceSets.configureEach {
        // Every declaration is documented, so one without KDoc fails the API docs
        reportUndocumented = true
    }
}
