// Validation functions and their errors, which the domain's factories are built from
plugins {
    id("commerce.kotlin")
}

dependencies {
    api(libs.kotlin.result)
}

dokka {
    dokkaSourceSets.configureEach {
        // Every declaration is documented, so one without KDoc fails the API docs
        reportUndocumented = true
    }
}
