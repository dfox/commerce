import org.jetbrains.dokka.gradle.engine.parameters.VisibilityModifier

// What every module shares. Each module declares its own dependencies, so that it can only use
// what it says it does, and api is for what its public types expose to the modules above it.
plugins {
    `java-library`
    id("org.jetbrains.kotlin.jvm")
    jacoco
    id("org.jetbrains.dokka")
}

group = "io.dfox.commerce"
version = "1.0.0-SNAPSHOT"

kotlin {
    jvmToolchain(21)
    compilerOptions {
        // The return-value checker only warns, so a dropped Result would otherwise still build
        allWarningsAsErrors = true
        freeCompilerArgs.add("-Xreturn-value-checker=full")
    }
}

jacoco {
    toolVersion = "0.8.14"
}

// The root gathers every module's docs into one site, so a module doesn't write a site of its own,
// which ./gradlew dokkaGenerate would otherwise do for each, beside the one worth reading
tasks.named("dokkaGeneratePublicationHtml") {
    enabled = false
}

tasks.named("logLinkDokkaGeneratePublicationHtml") {
    enabled = false
}

dokka {
    // A KDoc link that doesn't resolve fails, as a compiler warning does
    dokkaPublications.configureEach {
        failOnWarning = true
    }
    dokkaSourceSets.configureEach {
        // Each module's page says what it is and what's in it
        includes.from("module.md")
        // Much of what the docs explain is internal, such as KafkaEventLog and the topologies
        documentedVisibilities(VisibilityModifier.Public, VisibilityModifier.Protected, VisibilityModifier.Internal)
        // Every declaration is documented, so one without KDoc fails the API docs, as a link that
        // doesn't resolve does
        reportUndocumented = true
        sourceLink {
            localDirectory = layout.projectDirectory.dir("src")
            remoteUrl("https://github.com/dfox/commerce/tree/main/${project.name}/src")
            remoteLineSuffix = "#L"
        }
        // The classes generated from the Avro IDL have no KDoc, and the IDL is their documentation
        perPackageOption {
            matchingRegex = """io\.dfox\.commerce\.avro(\..*)?"""
            suppress = true
        }
    }
}

dependencies {
    testImplementation(kotlin("test"))
    // Gradle runs JUnit 5 through its launcher, which it no longer brings itself
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

val testRuns = gradle.sharedServices.registerIfAbsent("testRuns", TestRuns::class) {
    maxParallelUsages = 1
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    // One module's tests at a time, since each starts its own containers, as TestRuns explains
    usesService(testRuns)
    // Tests run at the same time, about one for each core, sharing each server's container, since a
    // test makes its own topics, keys and index there and spends most of its time waiting on them.
    // A class's own tests do too, since each gets an instance of its own, and ServerTest's 151 one
    // after another took six minutes while every other class had finished.
    systemProperty("junit.jupiter.execution.parallel.enabled", "true")
    systemProperty("junit.jupiter.execution.parallel.mode.default", "concurrent")
    systemProperty("junit.jupiter.execution.parallel.mode.classes.default", "concurrent")
    // At most one test for each core. Left to itself, JUnit adds threads while a class waits for
    // its tests, and so many ran at once, each with its own connections to every server, that the
    // test JVM ran out of files.
    val cores = Runtime.getRuntime().availableProcessors()
    systemProperty("junit.jupiter.execution.parallel.config.strategy", "fixed")
    systemProperty("junit.jupiter.execution.parallel.config.fixed.parallelism", cores)
    systemProperty("junit.jupiter.execution.parallel.config.fixed.max-pool-size", cores)
    // A test waiting on a server that never answers fails, saying where it waited, rather than holding up the build
    systemProperty("junit.jupiter.execution.timeout.default", "2m")
    // runTest, which testApplication runs in, gives up after a minute of its own, and a run of
    // shoppers takes about 40s alone, so on a busy CI runner it failed before the limit above
    systemProperty("kotlinx.coroutines.test.default_timeout", "2m")
}
