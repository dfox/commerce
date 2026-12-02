// What a node seeds the shop with, and the Seeder that saves it through the repositories
plugins {
    id("commerce.kotlin")
}

dependencies {
    // The seeder saves through the repositories, as the node that sweeps, and builds the product search
    api(project(":commerce-infrastructure"))
    // The catalog to seed is a JSON resource
    implementation(libs.jackson.module.kotlin)

    implementation(libs.logback.classic)

    // The seeder is tested against mocks of the repositories and stores it saves through
    testImplementation(testFixtures(project(":commerce-core")))
}

tasks.test {
    // As the application runs, since seeding draws placeholder photos
    systemProperty("java.awt.headless", "true")
}

dokka {
    dokkaSourceSets.configureEach {
        // Every declaration is documented, so one without KDoc fails the API docs
        reportUndocumented = true
    }
}
