import com.github.gradle.node.npm.task.NpmTask

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(ktorLibs.plugins.ktor)

    kotlin("plugin.serialization") version "2.0.21"
    id("com.google.devtools.ksp") version "2.3.4"
    id("com.github.node-gradle.node") version "7.1.0"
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

tasks.processResources {
    from(buildFrontend) {
        into("static")
    }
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
