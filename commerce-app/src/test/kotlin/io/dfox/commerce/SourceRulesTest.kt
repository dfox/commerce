package io.dfox.commerce

import com.lemonappdev.konsist.api.Konsist
import com.lemonappdev.konsist.api.declaration.KoInterfaceDeclaration
import com.lemonappdev.konsist.api.ext.provider.hasValidKDocParamTags
import com.lemonappdev.konsist.api.ext.provider.hasValidKDocReturnTag
import com.lemonappdev.konsist.api.verify.assertFalse
import com.lemonappdev.konsist.api.verify.assertTrue
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Rules about the code itself, which the compiler can't check. Each reads the code as Kotlin
 * declarations, so comments and strings can't break or satisfy a rule.
 */
class SourceRulesTest {

    private val production = Konsist.scopeFromProduction()
    private val core = Konsist.scopeFromProduction(moduleName = "commerce-core")
    private val http = Konsist.scopeFromProduction(moduleName = "commerce-http")

    /**
     * Calling unwrap means that the caller knows a result can't be an error, which is knowledge
     * that belongs with the type. The other accessors that throw for an error are the same thing,
     * and a wildcard import would hide any of them. getOrThrow is allowed, since no error in main
     * code is a Throwable, so the only form it can call is the one given the exception to throw,
     * which says the error would be a bug.
     */
    @Test
    fun `main code does not unwrap results`() {
        production.files
            .flatMap { it.imports }
            .assertFalse(additionalMessage = "Return the error, or make a factory that can't fail") {
                it.name in UNWRAPS || (it.isWildcard && it.name.startsWith("$RESULT_PACKAGE."))
            }
    }

    /**
     * Domain methods take an Instant, so that they stay pure and tests can set the time. now() in
     * service/Clock.kt is the only place that reads the clock, and services take it injected.
     */
    @Test
    fun `only now reads the clock`() {
        core.files
            .filter { it.nameWithExtension != "Clock.kt" }
            .flatMap { it.imports }
            .assertFalse(additionalMessage = "Take an Instant, or the service's injected clock") {
                it.name in CLOCKS
            }
    }

    /**
     * The domain and services say what happened through events and the service log, and how long
     * things take is measured around them, in infrastructure, so that they stay pure. Micrometer
     * isn't a dependency of commerce-core, and this keeps it that way.
     */
    @Test
    fun `only infrastructure measures`() {
        core.files
            .flatMap { it.imports }
            .assertFalse(additionalMessage = "Time it where it's called from, in infrastructure or commerce-app") {
                it.name.startsWith("$METRICS_PACKAGE.")
            }
    }

    /**
     * Routes call services and never see repositories, so that every change goes through a
     * service's rules and is published on its flows.
     */
    @Test
    fun `HTTP does not use repositories`() {
        http.files
            .flatMap { it.imports }
            .assertFalse(additionalMessage = "Call a service instead") { it.name.endsWith("Repository") }
    }

    /** Domain objects are immutable, and change only by applying events */
    @Test
    fun `domain has no mutable state`() {
        core.properties()
            .filter { it.resideInPackage("io.dfox.commerce.domain..") }
            .assertFalse(additionalMessage = "Return an event, and apply it to make a new object") {
                it.isVar ||it.type?.name?.startsWith("Mutable") == true
            }
    }

    /**
     * A string-wrapping value object, such as Sku, is only valid if it was checked, so it can only
     * be made through a factory that returns a Result. IDs wrap a Uuid, which is always valid.
     */
    @Test
    fun `string value objects can only be made valid`() {
        core.classes()
            .filter { it.hasValueModifier && it.primaryConstructor?.parameters?.singleOrNull()?.type?.name == "String" }
            .assertTrue(additionalMessage = "Make the constructor private, with a validating factory") {
                it.primaryConstructor?.hasPrivateModifier == true
            }
    }

    /**
     * An aggregate is made by its factories and changed by its events, so a public constructor
     * would let code skip its rules
     */
    @Test
    fun `aggregates can only be made through events`() {
        core.classes()
            .filter { aggregate -> aggregate.hasFunction { it.name.startsWith("apply") } }
            .assertTrue(additionalMessage = "Make the constructor private") {
                it.primaryConstructor?.hasPrivateModifier == true
            }
    }

    /**
     * A cart item's quantity is checked by the Cart that holds it, so only Cart may make one.
     * CartItem is nested in Cart, where private would hide its factory from Cart too, so it's
     * internal and this rule narrows it. Konsist doesn't see calls, so this reads each file's
     * text, and a comment naming the call elsewhere would fail it too.
     */
    @Test
    fun `only cart makes cart items`() {
        production.files
            .filterNot { it.path.endsWith("/domain/sales/cart/Cart.kt") }
            .assertFalse(additionalMessage = "Change the cart through its events, and let Cart make its items") {
                CART_ITEM_FACTORY.containsMatchIn(it.text)
            }
    }

    /**
     * An aggregate's restore takes any state, so only a store, which saved that state from an
     * aggregate, may use it. Like the rule above, this reads each file's text.
     */
    @Test
    fun `only stores restore aggregates`() {
        production.files
            .filterNot { it.packagee?.name?.startsWith("io.dfox.commerce.infrastructure") == true }
            .filterNot { file -> RESTORE_DEFINITION.containsMatchIn(file.text) }
            .assertFalse(additionalMessage = "Load the aggregate from its repository, or change it through its events") {
                AGGREGATE_RESTORE.containsMatchIn(it.text)
            }
    }

    /**
     * The markers aren't sealed, so nothing else makes a family extend its marker, and one that
     * didn't would be left out wherever the event stream and logger check a message's type
     */
    @Test
    fun `event and error families extend their markers`() {
        core.interfaces()
            .filter { it.marker() != null }
            .assertTrue(additionalMessage = "Extend the marker its name ends with: DomainEvent, DomainError, ServiceEvent or ServiceError") { family ->
                family.parents(indirectParents = true).any { it.name == family.marker() }
            }
    }

    /**
     * Each bounded context's domain is a package under domain, and uses only its own packages, the
     * shared root such as Money, and what other contexts put in their published packages. So a
     * context can change without the others noticing, and making something available to another
     * context is a visible move. docs/design/contexts.md has the map.
     */
    @Test
    fun `domain contexts use only what others publish`() {
        val forbidden = core.files.flatMap { file ->
            val context = contextOfPackage(file.packagee?.name) ?: return@flatMap emptyList()
            file.imports
                .filter { import -> contextOfImport(import.name).let { it != null && it != context } }
                .filterNot { import -> import.name.removePrefix("$DOMAIN.").split('.').getOrNull(1) == PUBLISHED }
                .map { import -> "${file.name}: $context imports ${import.name}" }
        }

        assertEquals(
            emptyList(),
            forbidden,
            "Use what the other context publishes, or move what's needed into its published package"
        )
    }

    /** The context that a domain package is in, which is the package after domain */
    private fun contextOfPackage(packageName: String?): String? =
        packageName?.takeIf { it.startsWith("$DOMAIN.") }?.removePrefix("$DOMAIN.")?.substringBefore('.')

    /**
     * The context that an import comes from, or null if it's from the shared root, such as Money or
     * Money.Companion.USD, whose first part is a type rather than a package
     */
    private fun contextOfImport(name: String): String? =
        name.takeIf { it.startsWith("$DOMAIN.") }
            ?.removePrefix("$DOMAIN.")
            ?.substringBefore('.')
            ?.takeIf { it.first().isLowerCase() }

    /**
     * Only the module that implements a server tests on it, so a module's tests can only fail for
     * its own code, and most of the build runs without Docker. Every other module tests against
     * mocks of the ports. The whole application is tested on every server by commerce-app's
     * integrated suite, which this leaves out.
     */
    @Test
    fun `only the module that implements a server tests on it`() {
        Konsist.scopeFromProject().files
            .filter { file -> file.sourceSetName != "main" && file.sourceSetName != "integrationTest" }
            .assertFalse(additionalMessage = "Mock the port, or move the test to the module that implements it or to the integrated suite") { file ->
                file.imports.any { import ->
                    // The modules whose servers this import is part of, such as all three for Testcontainers
                    val servers = SERVERS.filterValues { packages -> packages.any { import.name.startsWith(it) } }.keys
                    servers.isNotEmpty() && file.moduleName !in servers
                }
            }
    }

    /**
     * The API docs describe every function a module shows, so that a developer can follow them
     * without reading the code: what each parameter is, and what comes back. Dokka fails on a
     * declaration with no KDoc, and this checks the KDoc's tags. Private functions and overrides are
     * left out, since Dokka doesn't show the one and the other takes its interface's KDoc. The build
     * logic is left out too, since it's not part of the API docs.
     */
    @Test
    fun `every function describes its parameters and result`() {
        Konsist.scopeFromProduction()
            .slice { file -> file.moduleName != BUILD_LOGIC }
            .functions()
            .filterNot { function -> function.hasPrivateModifier || function.hasOverrideModifier }
            .assertTrue(additionalMessage = "Give it a KDoc with @param for each parameter, and @return unless it returns Unit") {
                it.hasKDoc && it.hasValidKDocParamTags() && it.hasValidKDocReturnTag()
            }
    }

    /**
     * A test's name is the sentence its report shows, so it reads as one, in lowercase like the
     * frontend's. @Test is what marks a test, so a test prefix only gets in the way of reading it.
     */
    @Test
    fun `tests are named with sentences`() {
        Konsist.scopeFromProject().functions()
            .filter { function -> function.hasAnnotationWithName("Test") }
            .assertTrue(additionalMessage = "Name it with a lowercase sentence in backticks, without a test prefix") {
                val first = it.name.substringBefore(' ')
                // A sentence may start with an acronym, such as HTTP or SKUs
                val lowercase = first.first().isLowerCase() || first.removeSuffix("s").none { char -> char.isLowerCase() }
                it.name.contains(' ') && first != "test" && lowercase
            }
    }

    /** Packages follow the domain, so a file's package must say where it is */
    @Test
    fun `packages match directories`() {
        Konsist.scopeFromProject().packages.assertTrue { it.hasMatchingPath }
    }

    /**
     * A file system that ignores case, such as macOS's by default, lets a package in a folder of
     * another case through the rule above, until a build on Linux can't find it
     */
    @Test
    fun `packages are lowercase`() {
        Konsist.scopeFromProject().packages.assertTrue(additionalMessage = "Name the package, and its folder, in lowercase") { pkg ->
            pkg.name == pkg.name.lowercase()
        }
    }

    /** The marker that this interface's package and name say it must extend, if it's a family and not a marker itself */
    private fun KoInterfaceDeclaration.marker() =
        FAMILIES.takeIf { families -> families.none { it.marker == name } }
            ?.firstOrNull { resideInPackage(it.packages) && hasNameEndingWith(it.suffix) }
            ?.marker

    private data class Family(val packages: String, val suffix: String, val marker: String)

    private companion object {
        const val DOMAIN = "io.dfox.commerce.domain"

        const val MESSAGING_PACKAGE = "io.dfox.commerce.infrastructure.messaging"

        /** The build's own code, which isn't part of the application or its API docs */
        const val BUILD_LOGIC = "build-logic"

        /** The package where a context puts what other contexts may use */
        const val PUBLISHED = "published"

        val FAMILIES = listOf(
            // Before Event, so that an integration event family isn't taken for a domain one
            Family("io.dfox.commerce.domain..", "IntegrationEvent", "IntegrationEvent"),
            Family("io.dfox.commerce.domain..", "Event", "DomainEvent"),
            Family("io.dfox.commerce.domain..", "Error", "DomainError"),
            Family("io.dfox.commerce.service..", "ServiceEvent", "ServiceEvent"),
            Family("io.dfox.commerce.service..", "ServiceError", "ServiceError")
        )

        /** Each module that implements a server, with what only its tests may use: the server's client, containers and code */
        val SERVERS = mapOf(
            "commerce-kafka" to listOf("org.apache.kafka.", "org.testcontainers.", "$MESSAGING_PACKAGE.kafka."),
            "commerce-opensearch" to listOf("org.testcontainers.", "io.dfox.commerce.infrastructure.search.opensearch."),
            "commerce-s3" to listOf("org.testcontainers.", "io.dfox.commerce.infrastructure.catalog.photo.s3.")
        )

        const val RESULT_PACKAGE = "com.github.michaelbull.result"

        val UNWRAPS = listOf("unwrap", "unwrapError", "expect", "expectError")
            .map { "$RESULT_PACKAGE.$it" }

        const val METRICS_PACKAGE = "io.micrometer"

        val CLOCKS = setOf("kotlin.time.Clock", "java.time.Clock", "java.time.Instant")

        /** A call, reference or import of CartItem's factory, with or without Companion */
        val CART_ITEM_FACTORY = Regex("""CartItem\s*(\.\s*Companion\s*)?(\.|::)\s*create\b""")

        val AGGREGATE_RESTORE = Regex("""\b[A-Z]\w*\s*(\.\s*Companion\s*)?(\.|::)\s*restore\b""")

        // An aggregate's own file defines its restore, and may call it there
        val RESTORE_DEFINITION = Regex("""\bfun\s+restore\b""")
    }
}
