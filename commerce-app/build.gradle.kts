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

    testImplementation(ktorLibs.server.testHost)
    // EventLogger is tested against mocks of the logs it reads
    testImplementation(testFixtures(project(":commerce-core")))
    // SourceRulesTest reads every module's code as Kotlin declarations
    testImplementation(libs.konsist)
}

// The whole application on Kafka, OpenSearch and SeaweedFS. Only the modules that implement them
// test on them otherwise, so this suite is where the parts are tested together, and check doesn't
// run it: ./gradlew integrationTest does
testing {
    suites {
        register<JvmTestSuite>("integrationTest") {
            dependencies {
                implementation(project())
                implementation(project(":commerce-core"))
                implementation(project(":commerce-messaging"))
                implementation(project(":commerce-infrastructure"))
                implementation(project(":commerce-kafka"))
                implementation(project(":commerce-search"))
                implementation(project(":commerce-opensearch"))
                implementation(project(":commerce-s3"))
                implementation(project(":commerce-http"))
                implementation(project(":commerce-seed"))
                // The Kotlin plugin only picks kotlin-test's JUnit 5 annotations for the test source set
                implementation("org.jetbrains.kotlin:kotlin-test-junit5")
                implementation(testFixtures(project(":commerce-core")))
                // Admins' sessions and tokens, sealed and signed with test keys, so the suite needn't run Keycloak
                implementation(testFixtures(project(":commerce-http")))
                // The fake payment processor's test cards, by name
                implementation(project(":commerce-fakepayments"))
                implementation(testFixtures(project(":commerce-messaging")))
                // And several nodes on a real broker, as a cluster, sharing a real search
                implementation(testFixtures(project(":commerce-kafka")))
                implementation(testFixtures(project(":commerce-opensearch")))
                implementation(testFixtures(project(":commerce-s3")))
                implementation(ktorLibs.server.testHost)
                implementation(ktorLibs.server.netty)
                implementation(libs.micrometer.registry.prometheus)
                // EventLoggerTest reads what the logger wrote
                implementation(libs.logback.classic)
                // The shoppers are run against the whole application, as a check that they and it agree
                implementation(project(":commerce-shoppers"))
                // Keycloak, for the one test that signs in for real
                implementation(libs.testcontainers)
            }
            targets.all {
                testTask.configure {
                    // As the application runs, since seeding draws placeholder photos
                    systemProperty("java.awt.headless", "true")
                    // Every test seeds a shop of its own, drawing a photo for each product, about one
                    // for each core at once, which Gradle's default 512 MB couldn't always hold
                    maxHeapSize = "1g"
                    // MetricsTest reads the dashboard and bench.sh from the project, and
                    // KeycloakTestServer the realm file and its theme
                    systemProperty("commerce.rootDir", rootDir.path)
                    inputs.file(rootProject.file("keycloak/commerce-realm.json")).withPropertyName("realm")
                    inputs.dir(rootProject.file("keycloak/themes")).withPropertyName("themes")
                }
            }
        }
    }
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
    // SourceRulesTest checks every module's code, most of which isn't on its classpath, so a change
    // to any of it, such as another module's tests, must run the rules again
    systemProperty("commerce.rootDir", rootDir.path)
    inputs.files(fileTree(rootDir) { include("*/src/**/*.kt") })
        .withPropertyName("sources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    // CoroutineDumpTest swaps the stdlib's coroutine probes for the coroutines library's, which the
    // JVM refuses when JaCoCo has instrumented only one of the two, and neither is ours to cover
    configure<JacocoTaskExtension> {
        excludes = listOf("kotlin.*", "kotlinx.*")
    }
}

// One report across every module, since the repositories are tested where they're implemented, and
// the routes through the whole application, whose suite's coverage is included once it has run
tasks.named<JacocoReport>("testCodeCoverageReport") {
    // Run after the suite when both are asked for, without making every report wait for it
    mustRunAfter(tasks.named("integrationTest"))
    executionData(fileTree(layout.buildDirectory.dir("jacoco")).include("integrationTest.exec"))
    val classes = classDirectories.from.toList()
    classDirectories.setFrom(
        files(classes).asFileTree.matching {
            // The collect overloads only pass their results on to the list version, which has the tests
            exclude("io/dfox/commerce/validation/CollectOverloadsKt*")
            // main only reads the environment and starts the servers, which the integrated suite does through TestServers
            exclude("io/dfox/commerce/MainKt*")
        }
    )
}

// Fails when the report falls below what the tests reach, so a change can't quietly leave code
// untested. It reads what the report does, so it runs after the integrated suite, as CI runs it.
// Every line and branch still missed is one docs/operating/build-and-test.md#coverage explains,
// and the thresholds sit a little under what's reached, since a few branches depend on timing,
// such as two reads of a log at once.
tasks.register<JacocoCoverageVerification>("testCodeCoverageVerification") {
    val report = tasks.named<JacocoReport>("testCodeCoverageReport").get()
    dependsOn(report.dependsOn)
    mustRunAfter(tasks.named("integrationTest"))
    executionData.from(report.executionData)
    classDirectories.from(report.classDirectories)
    sourceDirectories.from(report.sourceDirectories)
    violationRules {
        rule {
            limit {
                counter = "LINE"
                minimum = "0.993".toBigDecimal()
            }
            limit {
                counter = "BRANCH"
                minimum = "0.940".toBigDecimal()
            }
        }
    }
}
