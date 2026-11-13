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
    implementation(ktorLibs.client.cio)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlin.result)
    implementation(libs.jackson.module.kotlin)
    // Ktor's client logs through SLF4J, and the script reports what matters itself
    runtimeOnly(libs.slf4j.nop)
}
