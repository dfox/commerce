import com.github.gradle.node.npm.task.NpmTask

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(ktorLibs.plugins.ktor)

    kotlin("plugin.serialization") version "2.0.21"
    id("com.google.devtools.ksp") version "2.3.4"
    id("com.github.node-gradle.node") version "7.1.0"
    jacoco
}

group = "io.dfox.commerce"
version = "1.0.0-SNAPSHOT"

application {
    mainClass = "io.dfox.commerce.http.MainKt"
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        freeCompilerArgs.add("-Xreturn-value-checker=full")
    }
}

node {
    version = "26.13.0"
    download = true
    // The Node repository is declared in settings.gradle.kts. If the plugin added it to this
    // project, it would take precedence over the repositories declared there.
    distBaseUrl = null
    nodeProjectDir = layout.projectDirectory.dir("frontend")
}

val buildFrontend = tasks.register<NpmTask>("buildFrontend") {
    description = "Builds the React app."
    dependsOn(tasks.npmInstall)
    args = listOf("run", "build")
    inputs.dir("frontend/src")
    inputs.files(
        "frontend/index.html",
        "frontend/admin.html",
        "frontend/package.json",
        "frontend/package-lock.json",
        "frontend/tsconfig.json"
    )
    outputs.dir(layout.buildDirectory.dir("frontend"))
}

val testFrontend = tasks.register<NpmTask>("testFrontend") {
    description = "Runs the React app's tests."
    dependsOn(tasks.npmInstall)
    args = listOf("test")
    inputs.dir("frontend/src")
    inputs.files(
        "frontend/package.json",
        "frontend/package-lock.json",
        "frontend/tsconfig.json",
        "frontend/vitest.config.ts"
    )
}

tasks.test {
    dependsOn(testFrontend)
}

tasks.processResources {
    from(buildFrontend) {
        into("static")
    }
}

jacoco {
    toolVersion = "0.8.14"
}

tasks.jacocoTestReport {
    dependsOn(tasks.test)
    reports {
        xml.required = true
        html.required = true
    }
    // The collect overloads only pass their results on to the list version, which has the tests
    classDirectories.setFrom(
        files(classDirectories.files.map { dir ->
            fileTree(dir) { exclude("io/dfox/commerce/validation/CollectOverloadsKt*") }
        })
    )
}

dependencies {
    implementation(ktorLibs.server.config.yaml)
    implementation(ktorLibs.server.core)
    implementation(ktorLibs.server.netty)
    implementation(libs.logback.classic)
    implementation(ktorLibs.server.contentNegotiation)
    implementation(ktorLibs.server.autoHeadResponse)
    implementation(ktorLibs.server.sse)
    implementation("com.michael-bull.kotlin-result:kotlin-result:2.3.1")
    implementation("io.ktor:ktor-serialization-jackson:3.6.1")

    testImplementation(kotlin("test"))
    testImplementation(ktorLibs.server.testHost)
}
