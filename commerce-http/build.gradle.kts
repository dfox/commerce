import com.github.gradle.node.npm.task.NpmTask

// The HTTP API, its wire types and the React app it serves
plugins {
    id("commerce.kotlin")
    `java-test-fixtures`
    alias(libs.plugins.node)
}

dependencies {
    // Routes are configured with the services, on a Ktor Application
    api(project(":commerce-core"))
    api(ktorLibs.server.core)
    // commerceObjectMapper is shared with whatever else writes the API's types as JSON
    api(ktorLibs.serialization.jackson)
    implementation(ktorLibs.server.contentNegotiation)
    implementation(ktorLibs.server.sse)
    // A shopper's session is a cookie, sealed so a browser can neither read nor change it
    implementation(ktorLibs.server.sessions)
    // /admin takes an admin's session or a service account's bearer token
    implementation(ktorLibs.server.auth)
    // Keycloak's tokens are checked against its keys, which these fetch and keep
    implementation(ktorLibs.server.auth.jwt)
    // The server asks Keycloak for the tokens that a sign-in's code is for
    implementation(ktorLibs.client.core)
    implementation(ktorLibs.client.java)

    // The routes are tested on Ktor's test host, against mocks of the services
    testImplementation(testFixtures(project(":commerce-core")))
    testImplementation(ktorLibs.server.testHost)
    testImplementation(ktorLibs.client.mock)

    // Seal sessions and sign tokens with a test key, for the route tests and the integrated suite,
    // which sign admins in without Keycloak
    testFixturesImplementation(ktorLibs.server.sessions)
    testFixturesImplementation(ktorLibs.server.auth.jwt)
    testFixturesApi(ktorLibs.client.mock)
}

val frontend: Directory = rootProject.layout.projectDirectory.dir("frontend")

node {
    version = "26.13.0"
    download = true
    // The Node repository is declared in settings.gradle.kts. If the plugin added it to this
    // project, it would take precedence over the repositories declared there.
    distBaseUrl = null
    nodeProjectDir = frontend
    // Shared with the root, so that Node is downloaded once
    workDir = rootProject.layout.projectDirectory.dir(".gradle/nodejs")
    npmWorkDir = rootProject.layout.projectDirectory.dir(".gradle/npm")
}

val buildFrontend = tasks.register<NpmTask>("buildFrontend") {
    description = "Builds the React app."
    dependsOn(tasks.npmInstall)
    args = listOf("run", "build")
    inputs.dir(frontend.dir("src"))
    inputs.files(
        frontend.file("index.html"),
        frontend.file("admin.html"),
        frontend.file("log.html"),
        frontend.file("events.html"),
        frontend.file("records.html"),
        frontend.file("product.html"),
        frontend.file("cart.html"),
        frontend.file("package.json"),
        frontend.file("package-lock.json"),
        frontend.file("tsconfig.json")
    )
    // package.json builds into this module, whose resources serve it
    val bundles = layout.buildDirectory.dir("frontend")
    outputs.dir(bundles)
    // npm tasks aren't cacheable by default, but this one's inputs and outputs are all declared
    outputs.cacheIf { true }
    // The pages share chunks named by their hash, so an old build's chunks would otherwise pile up
    doFirst { bundles.get().asFile.deleteRecursively() }
}

val testFrontend = tasks.register<NpmTask>("testFrontend") {
    description = "Runs the React app's tests."
    dependsOn(tasks.npmInstall)
    args = listOf("test")
    inputs.dir(frontend.dir("src"))
    inputs.files(
        frontend.file("package.json"),
        frontend.file("package-lock.json"),
        frontend.file("tsconfig.json")
    )
    // The test script bundles the tests here. As an output, it lets Gradle skip the tests when
    // nothing they depend on has changed.
    val bundles = layout.buildDirectory.dir("frontend-test")
    outputs.dir(bundles)
    outputs.cacheIf { true }
    // Otherwise a deleted test's bundle would still run
    doFirst { bundles.get().asFile.deleteRecursively() }
}

// FrontendMirrorTest writes an example of every wire type that the frontend keeps its own copy of
val mirrorExamples = layout.buildDirectory.file("frontend-mirror/examples.ts")

tasks.test {
    dependsOn(testFrontend)
    systemProperty("commerce.frontendMirror.examples", mirrorExamples.get().asFile.path)
    systemProperty("commerce.frontendMirror.frontend", frontend.dir("src").asFile.path)
    outputs.file(mirrorExamples)
}

val checkFrontendMirrors = tasks.register<NpmTask>("checkFrontendMirrors") {
    description = "Type checks the server's examples of its wire types against the frontend's copies."
    dependsOn(tasks.npmInstall, tasks.test)
    args = listOf("run", "check-mirrors")
    inputs.file(mirrorExamples)
    inputs.dir(frontend.dir("src"))
    inputs.files(
        frontend.file("package.json"),
        frontend.file("package-lock.json"),
        frontend.file("tsconfig.json"),
        frontend.file("tsconfig.mirror.json")
    )
}

tasks.check {
    dependsOn(checkFrontendMirrors)
}

tasks.processResources {
    from(buildFrontend) {
        into("static")
    }
}
