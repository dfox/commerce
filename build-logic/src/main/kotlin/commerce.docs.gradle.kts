// Gathers every module's API docs into one site, to browse locally
plugins {
    // For the toolchain that serves the site
    `java-base`
    id("org.jetbrains.dokka")
}

dokka {
    moduleName = "Commerce"
    dokkaPublications.configureEach {
        failOnWarning = true
    }
}

// Dokka's link goes through IntelliJ's own server, which only works with the project open there,
// so serveDocs is the way to the site
tasks.named("logLinkDokkaGeneratePublicationHtml") {
    enabled = false
}

// The site's pages load their navigation with fetch, which a browser refuses for a page opened from
// a file, so the site is served, with the web server the JDK comes with
tasks.register<JavaExec>("serveDocs") {
    description = "Builds the API docs and serves them on http://localhost:8000"
    group = "documentation"
    dependsOn(tasks.named("dokkaGenerate"))
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
    mainModule = "jdk.httpserver"
    val site = layout.buildDirectory.dir("dokka/html")
    argumentProviders.add(CommandLineArgumentProvider { listOf("-d", site.get().asFile.absolutePath, "-p", "8000") })
}
