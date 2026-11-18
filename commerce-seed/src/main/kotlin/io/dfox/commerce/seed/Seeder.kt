package io.dfox.commerce.seed

import com.github.michaelbull.result.getOrElse
import com.github.michaelbull.result.getOrThrow
import com.github.michaelbull.result.map
import com.github.michaelbull.result.onErr
import io.dfox.commerce.domain.catalog.attribute.Attribute
import io.dfox.commerce.domain.catalog.attribute.AttributeAlreadyExists
import io.dfox.commerce.domain.catalog.attribute.AttributeRepository
import io.dfox.commerce.domain.catalog.photo.Photo
import io.dfox.commerce.domain.catalog.photo.PhotoStore
import io.dfox.commerce.domain.catalog.product.DuplicateSku
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.catalog.product.ProductAlreadyExists
import io.dfox.commerce.domain.catalog.product.ProductRepository
import io.dfox.commerce.domain.catalog.product.ProductVersionConflict
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.published.Sku
import io.dfox.commerce.infrastructure.catalog.search.IndexedProductSearch
import io.dfox.commerce.infrastructure.messaging.Sweeper
import io.dfox.commerce.service.inventory.Inventory
import io.dfox.commerce.service.now
import java.math.BigDecimal
import kotlin.time.Instant

/**
 * Seeds the shop with [seed], through the repositories, using the same events as anything else.
 * Seed data is part of the build, so a fixture the domain refuses is a bug, and throws.
 */
class Seeder(
    private val attributeRepository: AttributeRepository,
    private val productRepository: ProductRepository,
    private val inventory: Inventory,
    // Where photos' files are kept, which only their products' events name
    private val photoStore: PhotoStore,
    // Built once the products are seeded, since a new index holds nothing
    private val productSearch: IndexedProductSearch,
    private val sweeper: Sweeper,
    // What the shop starts with, which is only the small shop unless the caller asks for more
    private val seed: Seed = Fixtures.seed,
    private val clock: () -> Instant = ::now
) {
    // Whether this node has seeded since it last became the sweeper, which only seedShop changes,
    // as it starts and then in the seeding job, one after the other
    @Volatile
    private var seededAsSweeper = false

    /**
     * Seeds the shop, if this node is the one that sweeps and hasn't seeded since it became it, and
     * builds the search if it hasn't been. Each node calls it as it starts, and then the seeding
     * job does, so a node that takes over the sweeping finishes a seed that stopped part way, such
     * as when the node seeding a first start went. Everything is saved in its topic, so a later
     * seed finds the data already there: a product whose SKU or ID is taken was seeded before, and
     * is passed over, and a photo that's stored, or a product that has it, isn't stored or added
     * again. Its stock is received only if it has never had any, which the product's task
     * checks as it runs the command, so a seed can be repeated, even by two nodes at once, without
     * receiving it twice. The others read what's saved, from their own copy of every aggregate.
     *
     * A node that stops sweeping part way through stops seeding, and seeds again if it becomes the
     * sweeper again. The subscriptions start once the first call returns, since the search is
     * built before its subscription runs.
     */
    suspend fun seedShop() {
        if (!sweeper.sweepsHere()) {
            seededAsSweeper = false
            return
        }
        if (seededAsSweeper) {
            return
        }
        // A product needs its attributes, so they're seeded first
        Fixtures.attributes.forEach { attribute -> seedAttribute(attribute) }
        for (product in seed.products) {
            if (!sweeper.sweepsHere()) {
                return
            }
            seedProduct(product)
        }
        seedSearch()
        seededAsSweeper = true
    }

    private suspend fun seedSearch() {
        // A new search index holds nothing, but its subscription carries on from where it got
        // to, so it's built from every product before it starts, by one node, which also takes
        // in what was seeded before the subscription ran
        productSearch.buildIfNew()
    }

    /** Saves [attribute], unless an earlier seed did */
    private suspend fun seedAttribute(attribute: FixtureAttribute) {
        val created = Attribute.create(attribute.id, attribute.names, clock()).getOrThrow { error ->
            IllegalStateException("Seed attribute ${attribute.key} isn't valid: $error")
        }
        val _ = attributeRepository.save(created).onErr { error ->
            if (error !is AttributeAlreadyExists) {
                throw IllegalStateException("Seed attribute ${attribute.key} couldn't be saved: $error")
            }
        }
    }

    /** Saves [product], unless an earlier seed did, then its photo and its stock */
    private suspend fun seedProduct(product: FixtureProduct) {
        val sku = Sku.of(product.sku).getOrThrow { error ->
            IllegalStateException("Seed SKU ${product.sku} isn't valid: $error")
        }
        val id = productRepository.newId(sku)

        val created = Product.create(
            id = id,
            sku = product.sku,
            texts = product.texts,
            attributes = product.attributeValues,
            price = BigDecimal.valueOf(product.priceMinorUnits, 2),
            createdAt = clock()
        ).getOrThrow { error -> IllegalStateException("Seed product ${product.sku} isn't valid: $error") }

        val seeded = productRepository.save(created).map { id }.getOrElse { error ->
            when (error) {
                // Seeded by an earlier start
                is DuplicateSku -> productRepository.findBySku(sku)?.id
                is ProductAlreadyExists -> id
                else -> throw IllegalStateException("Seed product ${product.sku} couldn't be saved: $error")
            }
        }

        if (seeded != null) {
            seedPhoto(seeded, product.photo)
            seed.stockBySku[product.sku]?.let { quantity ->
                inventory.receiveFirst(seeded, quantity, clock()).getOrThrow { error ->
                    IllegalStateException("Seed stock for ${product.sku} couldn't be received: $error")
                }
            }
        }
    }

    /**
     * Stores [photo], unless an earlier seed did, and adds it to the product [id], unless it has it.
     * It's saved as the same event an admin's change would be. If another node seeding at the same
     * time added it first, the version conflict that this save meets is that node's, so it's left.
     */
    private suspend fun seedPhoto(id: ProductId, photo: FixturePhoto) {
        if (!photoStore.contains(photo.id)) {
            val bytes = Photo.of(photo.bytes()).getOrThrow { error ->
                IllegalStateException("Seed photo ${photo.key} isn't valid: $error")
            }
            photoStore.save(photo.id, bytes)
        }

        val product = productRepository.findById(id) ?: throw IllegalStateException("Product $id was seeded but isn't there")

        if (photo.id in product.photos) {
            return
        }

        val added = product.addPhoto(photo.id, clock()).getOrThrow { error ->
            IllegalStateException("Seed photo ${photo.key} couldn't be added to ${product.sku}: $error")
        }

        val _ = productRepository.save(added).onErr { error ->
            if (error !is ProductVersionConflict) {
                throw IllegalStateException("Seed photo ${photo.key} couldn't be saved on ${product.sku}: $error")
            }
        }
    }
}
