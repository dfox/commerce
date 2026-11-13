// The application: what puts the infrastructure together with the services and routes, and runs it
plugins {
    id("commerce.kotlin")
    alias(ktorLibs.plugins.ktor)
    `jacoco-report-aggregation`
}

application {
    mainClass = "io.dfox.commerce.MainKt"
}

dependencies {
    implementation(project(":commerce-core"))
    implementation(project(":commerce-messaging"))
    implementation(project(":commerce-infrastructure"))
    implementation(project(":commerce-kafka"))
    implementation(project(":commerce-store"))
    implementation(project(":commerce-redis"))
    implementation(project(":commerce-search"))
    implementation(project(":commerce-opensearch"))
    implementation(project(":commerce-http"))
    implementation(ktorLibs.server.netty)
    implementation(ktorLibs.server.autoHeadResponse)
    implementation(libs.logback.classic)
    // The catalog to seed is a JSON resource
    implementation(libs.jackson.module.kotlin)

    testImplementation(testFixtures(project(":commerce-core")))
    testImplementation(testFixtures(project(":commerce-messaging")))
    testImplementation(testFixtures(project(":commerce-infrastructure")))
    // The repositories are tested on a real Redis too, in a container
    testImplementation(testFixtures(project(":commerce-redis")))
    // And several nodes on a real broker, as a cluster, sharing a real search
    testImplementation(testFixtures(project(":commerce-kafka")))
    testImplementation(testFixtures(project(":commerce-opensearch")))
    testImplementation(ktorLibs.server.testHost)
    // The shoppers are run against the whole application, as a check that they and it agree
    testImplementation(project(":commerce-shoppers"))
    // SourceRulesTest reads every module's code as Kotlin declarations
    testImplementation(libs.konsist)
}

tasks.named<JavaExec>("run") {
    // Ahead of its jar, so that ./gradlew -t :commerce-http:processResources shows a frontend
    // change without restarting the server
    classpath = files(project(":commerce-http").layout.buildDirectory.dir("resources/main")) + classpath
}

tasks.test {
    // SourceRulesTest checks every module's code
    systemProperty("commerce.rootDir", rootDir.path)
}

// One report across every module, since the services are tested with the infrastructure, and the
// routes through the whole application
tasks.named<JacocoReport>("testCodeCoverageReport") {
    val classes = classDirectories.from.toList()
    // The collect overloads only pass their results on to the list version, which has the tests
    classDirectories.setFrom(
        files(classes).asFileTree.matching { exclude("io/dfox/commerce/validation/CollectOverloadsKt*") }
    )
}
