package io.dfox.commerce.infrastructure.catalog.search

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.getOrThrow
import com.github.michaelbull.result.map
import com.github.michaelbull.result.onErr
import com.github.michaelbull.result.toResultOr
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.attribute.AttributeValue
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.catalog.product.ProductCreated
import io.dfox.commerce.domain.catalog.product.ProductEvent
import io.dfox.commerce.domain.catalog.product.ProductRepository
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.infrastructure.messaging.DeadLetterRecorder
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.infrastructure.messaging.LogRecord
import io.dfox.commerce.infrastructure.messaging.Subscription
import io.dfox.commerce.infrastructure.search.SearchCursor
import io.dfox.commerce.infrastructure.search.SearchDocument
import io.dfox.commerce.infrastructure.search.SearchIndex
import io.dfox.commerce.infrastructure.search.SearchText
import io.dfox.commerce.service.ServiceLog
import io.dfox.commerce.service.catalog.search.AttributeValueCount
import io.dfox.commerce.service.catalog.search.ProductCursor
import io.dfox.commerce.service.catalog.search.ProductFilter
import io.dfox.commerce.service.catalog.search.ProductQuery
import io.dfox.commerce.service.catalog.search.ProductSearch
import io.dfox.commerce.service.catalog.search.SortLanguage
import kotlin.uuid.Uuid

/**
 * Products kept in a [SearchIndex] and kept up to date from the products topic by a subscription.
 * Each attribute a product has values for is a facet of its document, named by the attribute's ID.
 * An event only says that a product changed: the product is written as its repository has it now,
 * with its version, so the index passes over a write that's older than what it has. An event
 * delivered again, a rebuild that overlaps the subscription, and two nodes that both handle a
 * stream while it moves can only write a version again, never undo a later one.
 *
 * Products are never deleted, so a rebuild writes each one over the index as it is, and leaves
 * nothing behind that should have gone. It reads the whole topic on the node it was asked of, but
 * only acts on each product's creation, loading products a batch at a time, so it holds no more
 * than a batch.
 */
class IndexedProductSearch(
    private val products: EventLog<ProductEvent>,
    private val productRepository: ProductRepository,
    private val index: SearchIndex,
    private val serviceLog: ServiceLog,
    deadLetters: DeadLetterRecorder = DeadLetterRecorder.NONE
) : ProductSearch {
    init {
        if (index.sorts != SORTS) {
            throw IllegalArgumentException("The index sorts by ${index.sorts}, not by each language: $SORTS")
        }
    }

    val subscription = Subscription("product-search", products, serviceLog, deadLetters) { event ->
        indexChanged(event)
    }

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
        // So the admin who asked for it sees every product as soon as it's done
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
    private suspend fun indexChanged(event: ProductEvent): Result<Unit, ProductCopyBehind> =
        productRepository.findById(event.productId)
            ?.takeIf { product -> product.version >= event.sequenceNumber }
            .toResultOr { ProductCopyBehind(event.productId, event.sequenceNumber) }
            .map { product -> index.put(documentOf(product)) }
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
        index.putAll(found.values.map(::documentOf))
        return found.size
    }

    /**
     * Each product is found by its SKU, and its names and descriptions in every language, and
     * placed in each order by its name in that language, with its SKU after it so that products
     * with the same name keep a fixed order
     */
    private fun documentOf(product: Product): SearchDocument {
        return SearchDocument(
            id = product.id.toString(),
            version = product.version.toLong(),
            keywords = listOf(product.sku.value),
            text = product.translations.byLocale.values.map { it.name },
            body = product.translations.byLocale.values.map { it.description },
            facets = facetsOf(product.attributes.byAttribute),
            sortKeys = SortLanguage.entries.associate { language ->
                sortKey(language) to sortValue(product, language)
            }
        )
    }

    /** Every reader knows products' events, so a record that can't be read means the log is corrupt */
    private fun eventOf(record: LogRecord<ProductEvent>): ProductEvent =
        record.event.getOrThrow { error ->
            IllegalStateException("${record.log} ${record.position} can't be read: ${error.reason}")
        }

    private fun productIdOf(id: String) = ProductId(Uuid.parse(id))

    /** Each attribute is a facet named by its ID, so renaming one changes nothing in the index */
    private fun facetsOf(values: Map<AttributeId, Set<AttributeValue>>): Map<String, Set<String>> =
        values.entries.associate { (id, attributeValues) ->
            id.toString() to attributeValues
                .map { it.value }
                .toSet()
        }

    private fun attributeIdOf(facet: String) = AttributeId(Uuid.parse(facet))

    /** Only products' values are indexed, so one that isn't a value means the index is corrupt */
    private fun valueOf(value: String): AttributeValue =
        AttributeValue.of(value)
            .getOrThrow { error ->
                IllegalStateException("The index has an attribute value a product can't have: $value, $error")
            }

    companion object {
        /** The orders an index must keep for products, one for each language */
        val SORTS: Set<String> = SortLanguage.entries.map(::sortKey).toSet()

        private fun sortKey(language: SortLanguage): String = language.locale.toLanguageTag()

        private fun sortValue(
            product: Product,
            sortLanguage: SortLanguage
        ): String {
            val nameInLanguage = sortLanguage.nameIn(product.translations)
            return SearchText
                .normalize(nameInLanguage) + SKU_SEPARATOR + product.sku
        }

        // Sorts before any character a name has, so "Lamp" comes before "Lamp shade"
        private const val SKU_SEPARATOR = "\u0001"

        private const val BATCH_SIZE = 100
    }
}
