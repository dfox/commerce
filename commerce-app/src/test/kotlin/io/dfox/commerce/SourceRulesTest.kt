package io.dfox.commerce

import com.lemonappdev.konsist.api.Konsist
import com.lemonappdev.konsist.api.declaration.KoInterfaceDeclaration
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
     * and a wildcard import would hide any of them. Seeding in Dependencies is allowed for now.
     */
    @Test
    fun testMainCodeDoesNotUnwrapResults() {
        production.files
            .filter { it.nameWithExtension != "Dependencies.kt" }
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
    fun testOnlyNowReadsTheClock() {
        core.files
            .filter { it.nameWithExtension != "Clock.kt" }
            .flatMap { it.imports }
            .assertFalse(additionalMessage = "Take an Instant, or the service's injected clock") {
                it.name in CLOCKS
            }
    }

    /**
     * Routes call services and never see repositories, so that every change goes through a
     * service's rules and is published on its flows.
     */
    @Test
    fun testHttpDoesNotUseRepositories() {
        http.files
            .flatMap { it.imports }
            .assertFalse(additionalMessage = "Call a service instead") { it.name.endsWith("Repository") }
    }

    /** Domain objects are immutable, and change only by applying events */
    @Test
    fun testDomainHasNoMutableState() {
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
    fun testStringValueObjectsCanOnlyBeMadeValid() {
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
    fun testAggregatesCanOnlyBeMadeThroughEvents() {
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
    fun testOnlyCartMakesCartItems() {
        production.files
            .filterNot { it.path.endsWith("/domain/cart/Cart.kt") }
            .assertFalse(additionalMessage = "Change the cart through its events, and let Cart make its items") {
                CART_ITEM_FACTORY.containsMatchIn(it.text)
            }
    }

    /**
     * The markers aren't sealed, so nothing else makes a family extend its marker, and one that
     * didn't would be left out wherever the event stream and logger check a message's type
     */
    @Test
    fun testEventAndErrorFamiliesExtendTheirMarkers() {
        core.interfaces()
            .filter { it.marker() != null }
            .assertTrue(additionalMessage = "Extend the marker its name ends with: DomainEvent, DomainError, ServiceEvent or ServiceError") { family ->
                family.parents(indirectParents = true).any { it.name == family.marker() }
            }
    }

    /**
     * Each bounded context's domain uses only what the context map allows from another context's,
     * so that a context can change without the others noticing. Inventory, the catalogue and
     * payments know nothing of sales. Sales names other contexts' things by ID, and shares the
     * catalogue's Sku and ProductTranslations as a shared kernel. docs/contexts.md has the map.
     */
    @Test
    fun testDomainContextsUseOnlyWhatTheContextMapAllows() {
        val forbidden = core.files.flatMap { file ->
            val context = contextOf(file.packagee?.name) ?: return@flatMap emptyList()
            file.imports
                .filter { import -> contextOf(import.name.substringBeforeLast('.')).let { it != null && it != context } }
                .filterNot { import -> import.name in ALLOWED_ACROSS_CONTEXTS.getValue(context) }
                .map { import -> "${file.name}: $context imports ${import.name}" }
        }

        assertEquals(
            emptyList(),
            forbidden,
            "Refer to another context by ID, or add a deliberate exception to ALLOWED_ACROSS_CONTEXTS and docs/contexts.md"
        )
    }

    /** The context that a domain package belongs to, or null for the shared root such as Money */
    private fun contextOf(packageName: String?): String? =
        packageName
            ?.removePrefix("$DOMAIN.")
            ?.takeIf { packageName.startsWith("$DOMAIN.") }
            ?.substringBefore('.')
            ?.let { CONTEXTS[it] }

    /** Packages follow the domain, so a file's package must say where it is */
    @Test
    fun testPackagesMatchDirectories() {
        Konsist.scopeFromProject().packages.assertTrue { it.hasMatchingPath }
    }

    /** The marker that this interface's package and name say it must extend, if it's a family */
    private fun KoInterfaceDeclaration.marker() =
        FAMILIES.firstOrNull { resideInPackage(it.packages) && hasNameEndingWith(it.suffix) && name != it.marker }
            ?.marker

    private data class Family(val packages: String, val suffix: String, val marker: String)

    private companion object {
        const val DOMAIN = "io.dfox.commerce.domain"

        /** Which bounded context each domain package is in */
        val CONTEXTS = mapOf(
            "product" to "catalogue",
            "inventory" to "inventory",
            "cart" to "sales",
            "checkout" to "sales",
            "order" to "sales",
            "payment" to "payments"
        )

        /** What each context may import from another context's domain */
        val ALLOWED_ACROSS_CONTEXTS = mapOf(
            "catalogue" to emptySet(),
            "inventory" to setOf("$DOMAIN.product.ProductId"),
            "payments" to emptySet(),
            "sales" to setOf(
                "$DOMAIN.product.ProductId",
                // The shared kernel: an order keeps what was bought as the catalogue describes it
                "$DOMAIN.product.Sku",
                "$DOMAIN.product.ProductTranslations",
                "$DOMAIN.inventory.ReservationId"
            )
        )

        val FAMILIES = listOf(
            Family("io.dfox.commerce.domain..", "Event", "DomainEvent"),
            Family("io.dfox.commerce.domain..", "Error", "DomainError"),
            Family("io.dfox.commerce.service..", "ServiceEvent", "ServiceEvent"),
            Family("io.dfox.commerce.service..", "ServiceError", "ServiceError")
        )

        const val RESULT_PACKAGE = "com.github.michaelbull.result"

        val UNWRAPS = listOf("unwrap", "unwrapError", "expect", "expectError", "getOrThrow")
            .map { "$RESULT_PACKAGE.$it" }

        val CLOCKS = setOf("kotlin.time.Clock", "java.time.Clock", "java.time.Instant")

        /** A call, reference or import of CartItem's factory, with or without Companion */
        val CART_ITEM_FACTORY = Regex("""CartItem\s*(\.\s*Companion\s*)?(\.|::)\s*create\b""")
    }
}
