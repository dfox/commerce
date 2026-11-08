// What every module shares. Each module declares its own dependencies, so that it can only use
// what it says it does, and api is for what its public types expose to the modules above it.
plugins {
    `java-library`
    id("org.jetbrains.kotlin.jvm")
    jacoco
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

dependencies {
    testImplementation(kotlin("test"))
}
