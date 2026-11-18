// The application: what puts the infrastructure together with the services and routes, and runs it
plugins {
    id("commerce.kotlin")
    alias(ktorLibs.plugins.ktor)
    `jacoco-report-aggregation`
}

application {
    mainClass = "io.dfox.commerce.MainKt"
    // Seeding draws placeholder photos with AWT, which needs no screen, and on a Mac would
    // otherwise show the server in the Dock
    applicationDefaultJvmArgs = listOf("-Djava.awt.headless=true")
}

dependencies {
    implementation(project(":commerce-core"))
    implementation(project(":commerce-messaging"))
    implementation(project(":commerce-infrastructure"))
    implementation(project(":commerce-kafka"))
    implementation(project(":commerce-search"))
    implementation(project(":commerce-opensearch"))
    implementation(project(":commerce-s3"))
    implementation(project(":commerce-http"))
    implementation(project(":commerce-seed"))
    implementation(ktorLibs.server.netty)
    implementation(ktorLibs.server.autoHeadResponse)
    implementation(libs.logback.classic)
    // Each node's metrics, for Prometheus to scrape, with Ktor's own for its requests
    implementation(libs.micrometer.registry.prometheus)
    implementation(ktorLibs.server.metrics.micrometer)
    // The logger writes each record as a JSON envelope
    implementation(libs.jackson.module.kotlin)
    // COMMERCE_DEBUG_PROBES lets `kill -5` show where every coroutine is waiting, for load tests
    implementation(libs.kotlinx.coroutines.debug)

    testImplementation(testFixtures(project(":commerce-core")))
    // The fake payment processor's test cards, by name
    testImplementation(project(":commerce-fakepayments"))
    testImplementation(testFixtures(project(":commerce-messaging")))
    testImplementation(testFixtures(project(":commerce-infrastructure")))
    // And several nodes on a real broker, as a cluster, sharing a real search
    testImplementation(testFixtures(project(":commerce-kafka")))
    testImplementation(testFixtures(project(":commerce-opensearch")))
    testImplementation(testFixtures(project(":commerce-s3")))
    testImplementation(ktorLibs.server.testHost)
    // The shoppers are run against the whole application, as a check that they and it agree
    testImplementation(project(":commerce-shoppers"))
    // SourceRulesTest reads every module's code as Kotlin declarations
    testImplementation(libs.konsist)
}

// A node shows a browser the page that the balancer shows, while it starts, so there's one copy
tasks.processResources {
    from(rootProject.layout.projectDirectory.file("cluster/unavailable.html")) {
        into("pages")
    }
}

tasks.named<JavaExec>("run") {
    // Ahead of its jar, so that ./gradlew -t :commerce-http:processResources shows a frontend
    // change without restarting the server
    classpath = files(project(":commerce-http").layout.buildDirectory.dir("resources/main")) + classpath
}

tasks.test {
    // SourceRulesTest checks every module's code
    systemProperty("commerce.rootDir", rootDir.path)
    // As the application runs, since seeding draws placeholder photos
    systemProperty("java.awt.headless", "true")
    // CoroutineDumpTest swaps the stdlib's coroutine probes for the coroutines library's, which the
    // JVM refuses when JaCoCo has instrumented only one of the two, and neither is ours to cover
    configure<JacocoTaskExtension> {
        excludes = listOf("kotlin.*", "kotlinx.*")
    }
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
