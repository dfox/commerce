package io.dfox.commerce.infrastructure.catalog.search

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.andThen
import com.github.michaelbull.result.getOrThrow
import com.github.michaelbull.result.map
import com.github.michaelbull.result.onErr
import com.github.michaelbull.result.toResultOr
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.attribute.AttributeValue
import io.dfox.commerce.domain.catalog.family.ProductFamily
import io.dfox.commerce.domain.catalog.family.ProductFamilyEvent
import io.dfox.commerce.domain.catalog.family.ProductFamilyRepository
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.catalog.product.ProductCreated
import io.dfox.commerce.domain.catalog.product.ProductEvent
import io.dfox.commerce.domain.catalog.product.ProductJoinedFamily
import io.dfox.commerce.domain.catalog.product.ProductRepository
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.published.ProductText
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import io.dfox.commerce.infrastructure.messaging.DeadLetterRecorder
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.infrastructure.messaging.LogRecord
import io.dfox.commerce.infrastructure.messaging.Subscription
import io.dfox.commerce.infrastructure.search.SearchCursor
import io.dfox.commerce.infrastructure.search.SearchDocument
import io.dfox.commerce.infrastructure.search.SearchIndex
import io.dfox.commerce.service.ServiceError
import io.dfox.commerce.service.ServiceLog
import io.dfox.commerce.service.catalog.search.AttributeValueCount
import io.dfox.commerce.service.catalog.search.ListingCursor
import io.dfox.commerce.service.catalog.search.ProductCursor
import io.dfox.commerce.service.catalog.search.ProductFilter
import io.dfox.commerce.service.catalog.search.ProductQuery
import io.dfox.commerce.service.catalog.search.ProductSearch
import io.dfox.commerce.service.catalog.search.SortLanguage
import java.text.Normalizer
import java.util.Locale
import kotlin.uuid.Uuid

/**
 * Products kept in a [SearchIndex] and kept up to date from the products topic by a subscription.
 * Each attribute a product has values for is a facet of its document, named by the attribute's ID.
 * An event only says that a product changed: the product is written as its repository has it now,
 * with its version, so the index passes over a write that's older than what it has. An event
 * delivered again, a rebuild that overlaps the subscription, and two nodes that both handle a
 * stream while it moves can only write a version again, never undo a later one.
 *
 * A family's products are a group in the index, which is how a listing stands for all of them, and
 * a product's document has its family's text as well as its own. So a family's events write its
 * products again, and a document carries the product's version and its family's apart. A product
 * and its family changing at once are handled on their own, each reading a copy of the other that
 * may be a moment behind. The index refuses whichever write is behind the other on either version,
 * and the event is tried again once the copy has caught up, so the last write has both changes.
 *
 * Products are never deleted, so a rebuild writes each one over the index as it is, and leaves
 * nothing behind that should have gone. It reads the whole topic on the node it was asked of, but
 * only acts on each product's creation, loading products a batch at a time, so it holds no more
 * than a batch.
 *
 * @param products the products topic, which the subscription follows and a rebuild reads
 * @param families the product families topic, which the family subscription follows
 * @param productRepository the products, as each is now
 * @param familyRepository the families, as each is now
 * @param index the index, which must sort by [SORTS]
 * @param serviceLog where the subscriptions report what fails
 * @param deadLetters where the subscriptions record an event that keeps failing
 * @throws IllegalArgumentException if [index] doesn't sort by [SORTS]
 */
class IndexedProductSearch(
    private val products: EventLog<ProductEvent>,
    private val families: EventLog<ProductFamilyEvent>,
    private val productRepository: ProductRepository,
    private val familyRepository: ProductFamilyRepository,
    private val index: SearchIndex,
    private val serviceLog: ServiceLog,
    deadLetters: DeadLetterRecorder = DeadLetterRecorder.NONE
) : ProductSearch {
    init {
        if (index.sorts != SORTS) {
            throw IllegalArgumentException("The index sorts by ${index.sorts}, not by each language: $SORTS")
        }
    }

    /** The subscription that writes each product an event changed */
    val subscription = Subscription(name = "product-search", log = products, serviceLog, deadLetters) { event ->
        indexChanged(event)
    }

    /** The subscription that writes each product of a family an event changed */
    val familySubscription = Subscription(name = "product-search-families", log = families, serviceLog, deadLetters) { event ->
        indexFamily(event)
    }

    /** Finds a page of products in the index, by the name in the language asked for */
    override suspend fun search(
        query: ProductQuery,
        filter: ProductFilter,
        language: SortLanguage,
        after: ProductCursor?,
        size: Int
    ): Page<ProductId, ProductCursor> {
        val found = index.find(
            text = query.text,
            sort = sortKey(language),
            after = after?.let { SearchCursor(it.rank, it.key, it.productId.toString()) },
            limit = size,
            filters = facetsOf(filter.byAttribute)
        )
        return Page(
            items = found.ids.map(::productIdOf),
            next = found.next?.let { ProductCursor(it.rank, it.sortKey, productIdOf(it.id)) }
        )
    }

    /** Finds a page of listings in the index, one for each family's group, by the name in the language asked for */
    override suspend fun searchListings(
        query: ProductQuery,
        filter: ProductFilter,
        language: SortLanguage,
        after: ListingCursor?,
        size: Int
    ): Page<ProductId, ListingCursor> {
        val found = index.find(
            text = query.text,
            sort = listingSortKey(language),
            after = after?.let { SearchCursor(it.rank, it.key, it.listingId.toString()) },
            limit = size,
            filters = facetsOf(filter.byAttribute),
            grouped = true
        )
        return Page(
            items = found.ids.map(::productIdOf),
            next = found.next?.let { ListingCursor(it.rank, it.sortKey, Uuid.parse(it.id)) }
        )
    }

    /** Counts each attribute's values among the products the index finds */
    override suspend fun countValues(
        query: ProductQuery,
        filter: ProductFilter,
        limit: Int
    ): Map<AttributeId, List<AttributeValueCount>> =
        index.countFacets(
            text = query.text,
            filters = facetsOf(filter.byAttribute),
            limit
        ).entries.associate { (facet, counts) ->
            attributeIdOf(facet) to counts
                .map { AttributeValueCount(valueOf(it.value), it.count) }
        }

    /**
     * Writes every product the topic has created over the index, a batch at a time, then marks the index
     * built, and refreshes it, so the admin who asked for it sees every product as soon as it's done
     */
    override suspend fun rebuild(): Int {
        var indexed = 0
        val created = mutableListOf<ProductId>()
        products.readAll().collect { record ->
            val event = eventOf(record)
            if (event is ProductCreated) {
                created += event.productId
                if (created.size == BATCH_SIZE) {
                    indexed += indexAll(created)
                    created.clear()
                }
            }
        }
        indexed += indexAll(created)
        index.markBuilt()
        index.refresh()
        return indexed
    }

    /**
     * Builds the search from the products topic unless the index has been built, as when it's
     * new. It goes by the index's mark rather than whether it holds anything, since another node's
     * subscription may already have put a product in a new index, which would otherwise leave
     * every other product out of it.
     */
    suspend fun buildIfNew() {
        if (!index.isBuilt()) {
            val _ = rebuild()
        }
    }

    /** Writes the product that [event] changed as its copy has it, once the copy has the event */
    private suspend fun indexChanged(event: ProductEvent): Result<Unit, ServiceError> =
        productRepository.findById(event.productId)
            ?.takeIf { product -> product.version >= event.sequenceNumber }
            .toResultOr { ProductCopyBehind(event.productId, event.sequenceNumber) }
            .andThen { product ->
                val family = product.familyId?.let { familyRepository.findById(it) }
                if (event is ProductJoinedFamily && family?.has(product) != true) {
                    // The family listed it before it joined, so this copy of the family is behind
                    Err(ProductFamilyCopyBehind(event.familyId))
                }
                else if (index.put(documentOf(product, family))) {
                    Ok(Unit)
                }
                else {
                    Err(SearchWriteBehind(setOf(product.id)))
                }
            }
            .onErr { error -> serviceLog.recordError(error) }

    /** Writes the products of the family that [event] changed, once the family's copy has the event */
    private suspend fun indexFamily(event: ProductFamilyEvent): Result<Unit, ServiceError> =
        familyRepository.findById(event.familyId)
            ?.takeIf { family -> family.version >= event.sequenceNumber }
            .toResultOr { ProductFamilyCopyBehind(event.familyId) }
            .andThen { family ->
                // A product that hasn't joined yet is written when it does
                val products = productRepository.findByIds(family.products.map { it.productId }.toSet()).values.filter(family::has)
                val refused = index.putAll(products.map { product -> documentOf(product, family) })
                if (refused.isEmpty()) Ok(Unit) else Err(SearchWriteBehind(refused.map(::productIdOf).toSet()))
            }
            .onErr { error -> serviceLog.recordError(error) }

    /**
     * Writes each of [ids]' products as they are now, and returns how many. Each was created in the
     * topic, which a read of its copy catches up with, so one that's missing is a bug.
     */
    private suspend fun indexAll(ids: List<ProductId>): Int {
        if (ids.isEmpty()) {
            return 0
        }
        val found = productRepository.findByIds(ids.toSet())
        val missing = ids.toSet() - found.keys
        if (missing.isNotEmpty()) {
            throw IllegalStateException("Products created in ${products.name} have no copy: $missing")
        }
        val familiesById = familyRepository.findByIds(found.values.mapNotNull { it.familyId }.toSet())
        // One that's refused is behind what a subscription wrote, which has the later change
        val _ = index.putAll(found.values.map { product -> documentOf(product, product.familyId?.let { familiesById[it] }) })
        return found.size
    }

    /**
     * Each product is found by its SKU, and its own and its family's names and descriptions in
     * every language. It's placed in each order of products by its name in that language, with its
     * SKU after it so that products with the same name keep a fixed order, and in each order of
     * listings by its family's, or by its own if it's in none. [family] is the one it names, which
     * it's only in once the family lists it.
     */
    private fun documentOf(product: Product, family: ProductFamily?): SearchDocument {
        val joined = family?.takeIf { it.has(product) }
        val translations = listOfNotNull(product.translations, joined?.translations)
        return SearchDocument(
            id = product.id.toString(),
            // The family is named by its ID, so a product that moves isn't compared on its old one
            versions = mapOf(PRODUCT_VERSION to product.version.toLong()) +
                listOfNotNull(family?.let { "family:${it.id}" to it.version.toLong() }),
            keywords = listOf(product.sku.value),
            text = byLocale(translations) { it.name },
            body = byLocale(translations) { it.description },
            facets = facetsOf(product.attributes.byAttribute),
            sortKeys = SortLanguage.entries.associate { language ->
                sortKey(language) to sortValue(product, language)
            } + SortLanguage.entries.associate { language ->
                listingSortKey(language) to
                    (joined?.let { sortValue(it.translations, it.id.toString(), language) } ?: sortValue(product, language))
            },
            group = joined?.id?.toString() ?: product.id.toString()
        )
    }

    /** What [part] picks from each of [translations]' text, in each locale, where several have one */
    private fun byLocale(translations: List<ProductTranslations>, part: (ProductText) -> String): Map<Locale, List<String>> =
        translations.flatMap { it.byLocale.entries }.groupBy(
            keySelector = { (locale, _) -> locale },
            valueTransform = { (_, text) -> part(text) }
        )

    /** Every reader knows products' events, so a record that can't be read means the log is corrupt */
    private fun eventOf(record: LogRecord<ProductEvent>): ProductEvent =
        record.event.getOrThrow { error ->
            IllegalStateException("${record.log} ${record.position} can't be read: ${error.reason}")
        }

    /** The product whose ID an index gave */
    private fun productIdOf(id: String) = ProductId(Uuid.parse(id))

    /** Each attribute is a facet named by its ID, so renaming one changes nothing in the index */
    private fun facetsOf(values: Map<AttributeId, Set<AttributeValue>>): Map<String, Set<String>> =
        values.entries.associate { (id, attributeValues) ->
            id.toString() to attributeValues
                .map { it.value }
                .toSet()
        }

    /** The attribute a facet is named by */
    private fun attributeIdOf(facet: String) = AttributeId(Uuid.parse(facet))

    /** Only products' values are indexed, so one that isn't a value means the index is corrupt */
    private fun valueOf(value: String): AttributeValue =
        AttributeValue.of(value)
            .getOrThrow { error ->
                IllegalStateException("The index has an attribute value a product can't have: $value, $error")
            }

    /** The orders an index must keep, and how a product is placed in them */
    companion object {
        /** The orders an index must keep, for products and for listings in each language */
        val SORTS: Set<String> = SortLanguage.entries.flatMap { listOf(sortKey(it), listingSortKey(it)) }.toSet()

        /** The order of products by the name in [language] */
        private fun sortKey(language: SortLanguage): String = language.locale.toLanguageTag()

        /** The order of listings by the name in [language] */
        private fun listingSortKey(language: SortLanguage): String = "listing-${sortKey(language)}"

        /** [product]'s key in the order by the name in [language], its SKU breaking a tie */
        private fun sortValue(product: Product, language: SortLanguage): String =
            sortValue(product.translations, product.sku.value, language)

        /** By the name in [language], then [tieBreak] */
        private fun sortValue(translations: ProductTranslations, tieBreak: String, language: SortLanguage): String =
            normalize(language.nameIn(translations)) + TIE_SEPARATOR + tieBreak

        /**
         * [name] without its case and accents, and with compatibility characters such as `ﬁ` spelled
         * out, so that `Lámpara` sorts with `lampara`. Case is folded without a locale, so it's the
         * same on every machine.
         */
        private fun normalize(name: String): String =
            Normalizer.normalize(name, Normalizer.Form.NFKD)
                .replace(ACCENTS, "")
                .lowercase(Locale.ROOT)
                .trim()

        /** The marks that decomposing a letter leaves, such as an accent */
        private val ACCENTS = Regex("\\p{M}+")

        /** What comes between a name and what breaks a tie, which sorts below every character a name has */
        private const val TIE_SEPARATOR = "\u0001"

        /** What a document names its product's version by */
        private const val PRODUCT_VERSION = "product"

        /** How many products a rebuild loads at once */
        private const val BATCH_SIZE = 100
    }
}
