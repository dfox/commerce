// The whole project's API docs, which ./gradlew dokkaGenerate writes to build/dokka/html
plugins {
    id("commerce.docs")
}

dependencies {
    subprojects.forEach { module -> dokka(project(module.path)) }
}
