// The domain and the services, which depend on no framework or infrastructure
plugins {
    id("commerce.kotlin")
    `java-test-fixtures`
}

dependencies {
    // Validation errors and results are part of the domain's own types
    api(project(":commerce-validation"))
    api(libs.kotlin.result)
    // Repositories and services publish on SharedFlows
    api(libs.kotlinx.coroutines.core)

    testFixturesImplementation(kotlin("test"))

    // Services are tested against mocks of the ports they take, so their tests need no servers
    testFixturesApi(libs.mockk)
}

dokka {
    dokkaSourceSets.configureEach {
        // Every declaration is documented, so one without KDoc fails the API docs
        reportUndocumented = true
    }
}
