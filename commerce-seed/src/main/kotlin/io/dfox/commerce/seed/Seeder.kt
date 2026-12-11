package io.dfox.commerce.seed

import io.dfox.commerce.domain.catalog.family.ProductFamily
import io.dfox.commerce.domain.catalog.family.ProductFamilyAlreadyExists
import io.dfox.commerce.domain.catalog.family.ProductFamilyEvent
import io.dfox.commerce.domain.catalog.family.ProductFamilyRepository
import io.dfox.commerce.domain.catalog.family.ProductFamilyVersionConflict
import io.dfox.commerce.domain.catalog.family.VariantValues
import com.github.michaelbull.result.get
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
import io.dfox.commerce.domain.catalog.product.ProductEvent
import io.dfox.commerce.domain.catalog.product.ProductPhotoAdded
import io.dfox.commerce.domain.catalog.product.ProductRepository
import io.dfox.commerce.domain.catalog.product.ProductVersionConflict
import io.dfox.commerce.domain.catalog.published.PhotoId
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.published.Sku
import io.dfox.commerce.domain.catalog.showcase.DuplicateShowcaseName
import io.dfox.commerce.domain.catalog.showcase.Showcase
import io.dfox.commerce.domain.catalog.showcase.ShowcaseName
import io.dfox.commerce.domain.catalog.showcase.ShowcaseRepository
import io.dfox.commerce.infrastructure.catalog.search.IndexedProductSearch
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.infrastructure.messaging.Sweeper
import io.dfox.commerce.service.Actor
import io.dfox.commerce.service.inventory.Inventory
import io.dfox.commerce.service.now
import kotlinx.coroutines.currentCoroutineContext
import java.math.BigDecimal
import java.util.UUID
import kotlin.time.Instant
import kotlin.uuid.toKotlinUuid

/**
 * Seeds the shop with [seed], through the repositories, using the same events as anything else.
 * Seed data is part of the build, so a fixture the domain refuses is a bug, and throws.
 *
 * @param attributeRepository where attributes are saved
 * @param productRepository where products are saved
 * @param productFamilyRepository where families are saved
 * @param showcaseRepository where the home page's showcase is saved
 * @param inventory where stock is received
 * @param photoStore where photos' files are kept, which only their products' events name
 * @param productSearch the product search, built once the products are seeded, since a new index
 * holds nothing
 * @param sweeper says whether this node is the one that sweeps, which seeds
 * @param seed what the shop starts with, which is only the small shop unless the caller asks for more
 * @param generatedImages where the products' generated images are, if there are any, or else every
 * photo is a placeholder
 * @param products the products topic, which says which photos an earlier seed added, so an image
 * drawn again takes the place of the one before, or null to leave earlier images where they are
 * @param clock the time, which each event is made at
 */
class Seeder(
    private val attributeRepository: AttributeRepository,
    private val productRepository: ProductRepository,
    private val productFamilyRepository: ProductFamilyRepository,
    private val showcaseRepository: ShowcaseRepository,
    private val inventory: Inventory,
    private val photoStore: PhotoStore,
    private val productSearch: IndexedProductSearch,
    private val sweeper: Sweeper,
    private val seed: Seed = Fixtures.seed,
    private val generatedImages: GeneratedImages? = null,
    private val products: EventLog<ProductEvent>? = null,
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
     * is passed over, as is one in a family, and a photo that's stored, or a product that has it,
     * isn't stored or added again. Its stock is received only if it has never had any, which the
     * product's task checks as it runs the command, so a seed can be repeated, even by two nodes at
     * once, without receiving it twice. The others read what's saved, from their own copy of every
     * aggregate.
     *
     * A node that stops sweeping part way through stops seeding, and seeds again if it becomes the
     * sweeper again. The subscriptions start once the first call returns, since the search is built
     * before its subscription runs.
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
        val seededBefore = if (generatedImages != null) photosSeededBefore() else emptyMap()
        for (product in seed.products) {
            if (!sweeper.sweepsHere()) {
                return
            }
            seedProduct(product, seededBefore)
            generatedImages?.writePrompt(product)
        }
        for (family in seed.families) {
            if (!sweeper.sweepsHere()) {
                return
            }
            seedFamily(family)
        }
        seedShowcase()
        seedSearch()
        seededAsSweeper = true
    }

    /** Builds the product search from every product, if it's new */
    private suspend fun seedSearch() {
        // A new search index holds nothing, but its subscription carries on from where it got
        // to, so it's built from every product before it starts, by one node, which also takes
        // in what was seeded before the subscription ran
        productSearch.buildIfNew()
    }

    /**
     * Creates the home page's showcase with the seed's featured products, unless an earlier seed
     * did. It's created with them in one event, so a seed that stops part way leaves it whole or
     * not there at all, and one that's there is left as it is, since an admin may have changed it.
     */
    private suspend fun seedShowcase() {
        if (showcaseRepository.findByName(ShowcaseName.HOME) != null) {
            return
        }
        val products = seed.featuredSkus.map { featured ->
            val sku = Sku.of(featured).getOrThrow { error -> IllegalStateException("Featured SKU $featured isn't valid: $error") }
            productRepository.findBySku(sku)?.id ?: throw IllegalStateException("Featured product $featured isn't in the seed")
        }
        val created = Showcase.create(showcaseRepository.newId(ShowcaseName.HOME), ShowcaseName.HOME, products, clock()).getOrThrow { error ->
            IllegalStateException("The seed's featured products can't all be shown: $error")
        }
        // Another node seeding at the same time created it first
        val _ = showcaseRepository.save(created).onErr { error ->
            if (error !is DuplicateShowcaseName) {
                throw IllegalStateException("The home showcase couldn't be saved: $error")
            }
        }
    }

    /**
     * Saves [family], unless an earlier seed did, and puts each of its products in it that isn't
     * yet. A product's values are its own as they are now, which an admin may have changed since it
     * was seeded. For the same reason, a product that's in another family, or that this one
     * refuses, is left as it is. If another node seeding at the same time changed the family first,
     * the rest is left to it.
     */
    private suspend fun seedFamily(family: FixtureFamily) {
        val created = ProductFamily.create(family.id, family.texts, family.attributes, clock()).getOrThrow { error ->
            IllegalStateException("Seed family ${family.sku} isn't valid: $error")
        }
        var seeded = productFamilyRepository.save(created).map { ProductFamily.applyCreate(created) }.getOrElse { error ->
            if (error !is ProductFamilyAlreadyExists) {
                throw IllegalStateException("Seed family ${family.sku} couldn't be saved: $error")
            }
            // Null if another node created it a moment ago, and this one's copy doesn't have it yet
            productFamilyRepository.findById(family.id)
        } ?: return

        for (productSku in family.productSkus) {
            val sku = Sku.of(productSku).getOrThrow { error -> IllegalStateException("Seed SKU $productSku isn't valid: $error") }
            val product = productRepository.findBySku(sku)
                ?: throw IllegalStateException("Seed family ${family.sku}'s product $productSku isn't in the seed")
            if (product.familyId == null) {
                seeded = seedFamilyProduct(seeded, product) ?: return
            }
        }
    }

    /**
     * [family] with [product], which is in none, in it, or as it is if it refuses the product. The
     * family is saved first, as an admin's change is. Null if another change was saved first.
     */
    private suspend fun seedFamilyProduct(family: ProductFamily, product: Product): ProductFamily? {
        // Listed already if an earlier seed stopped before the product joined
        val values = family.valuesOf(product.id) ?: VariantValues.of(product.attributes, family.attributes.toSet()).get() ?: return family
        val adding = family.addProduct(product.id, values, clock())
        if (adding.isErr) {
            return family
        }
        val added = adding.get()
        val listed = if (added == null) family else saveFamilyChange(family, added) ?: return null

        val joined = product.joinFamily(family.id, values, clock()).getOrThrow { error ->
            IllegalStateException("${product.sku} is in no family, but couldn't join ${family.id}: $error")
        } ?: return listed
        val _ = productRepository.save(joined).onErr { error ->
            // Left for the next seed, or the node that changed it, to finish
            if (error !is ProductVersionConflict) {
                throw IllegalStateException("${product.sku} couldn't join seed family ${family.id}: $error")
            }
        }
        return listed
    }

    /**
     * Saves [event], a change to [family], and returns the family it makes, or null if it met a
     * version conflict.
     */
    private suspend fun saveFamilyChange(family: ProductFamily, event: ProductFamilyEvent): ProductFamily? =
        productFamilyRepository.save(event).map { family.applyEvent(event) }.getOrElse { error ->
            if (error !is ProductFamilyVersionConflict) {
                throw IllegalStateException("Seed family ${family.id} couldn't be changed: $error")
            }
            null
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
    /**
     * The photos that seeding added to each product before, found by the actor each event names,
     * which is the one seeding now, so a photo an admin added is never among them. None if seeding
     * runs without an actor, or there's no topic to read.
     */
    private suspend fun photosSeededBefore(): Map<ProductId, Set<PhotoId>> {
        val seeding = currentCoroutineContext()[Actor] ?: return emptyMap()
        val added = mutableMapOf<ProductId, MutableSet<PhotoId>>()
        products?.readAll()?.collect { record ->
            val event = record.event.get()
            if (event is ProductPhotoAdded && record.actor == seeding) {
                added.getOrPut(event.productId) { mutableSetOf() } += event.photoId
            }
        }
        return added
    }

    /** Seeds [product], with its photo, which takes the place of any in [seededBefore] that earlier seeds added */
    private suspend fun seedProduct(product: FixtureProduct, seededBefore: Map<ProductId, Set<PhotoId>>) {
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
            val saved = productRepository.findById(seeded) ?: throw IllegalStateException("Product $seeded was seeded but isn't there")
            seedPhoto(saved, seededBefore[saved.id].orEmpty())
            seed.stockBySku[product.sku]?.let { quantity ->
                inventory.receiveFirst(seeded, quantity, clock()).getOrThrow { error ->
                    IllegalStateException("Seed stock for ${product.sku} couldn't be received: $error")
                }
            }
        }
    }

    /**
     * The photo to seed for [product]: its generated image if there is one, or else a placeholder.
     * A placeholder's ID comes from the SKU, and a generated image's from its bytes as well, so a
     * new image gets a new ID. A photo never changes once it's served, since browsers keep it for
     * good, so a new image has to be a new photo rather than new bytes under an old ID.
     */
    private fun seedPhotoFor(product: Product): Pair<PhotoId, Photo> {
        val image = generatedImages?.imageFor(product.sku.value)
        val (id, bytes) = if (image != null) {
            photoIdOf("photo:${product.sku}:".toByteArray() + image) to image
        }
        else {
            placeholderIdOf(product) to PlaceholderPhotos.of(product.sku.value, product.name)
        }
        val photo = Photo.of(bytes).getOrThrow { error ->
            IllegalStateException("Seed photo for ${product.sku} isn't valid: $error")
        }
        return id to photo
    }

    /**
     * Stores [product]'s seed photo, unless an earlier seed did, and adds it to the product, unless
     * it has it. A generated image takes the placeholder's place, and the place of any image in
     * [seededBefore], which an earlier seed added before the image was drawn again, each removed
     * once the image is on the product, so the product always shows a photo. Each change is saved as the same
     * event an admin's would be. If another node seeding at the same time changed the product
     * first, the version conflict that a save meets is that node's, so the rest is left to it.
     */
    private suspend fun seedPhoto(product: Product, seededBefore: Set<PhotoId>) {
        val (photoId, photo) = seedPhotoFor(product)
        if (!photoStore.contains(photoId)) {
            photoStore.save(photoId, photo)
        }

        val withPhoto = if (photoId in product.photos) {
            product
        }
        else {
            val added = product.addPhoto(photoId, clock()).getOrThrow { error ->
                IllegalStateException("Seed photo $photoId couldn't be added to ${product.sku}: $error")
            }
            savePhotoChange(product, added) ?: return
        }

        // Checked even when the image was already there, in case an earlier seed stopped before removing them
        val replaced = (seededBefore + placeholderIdOf(product)) - photoId
        var current = withPhoto
        for (earlier in replaced.filter { it in withPhoto.photos }) {
            val removed = current.removePhoto(earlier, clock()).getOrThrow { error ->
                IllegalStateException("Seed photo $earlier couldn't be removed from ${product.sku}: $error")
            }
            current = savePhotoChange(current, removed) ?: return
        }
    }

    /**
     * Saves [event], a change to [product]'s photos, and returns the product it makes, or null if
     * it met a version conflict.
     */
    private suspend fun savePhotoChange(product: Product, event: ProductEvent): Product? =
        productRepository.save(event).map { product.applyEvent(event) }.getOrElse { error ->
            if (error !is ProductVersionConflict) {
                throw IllegalStateException("Seed photos couldn't be saved on ${product.sku}: $error")
            }
            null
        }

    /** The ID of [product]'s placeholder photo */
    private fun placeholderIdOf(product: Product) = photoIdOf("photo:${product.sku}".toByteArray())

    /**
     * The ID of a seed photo, which comes from [key], what it is, so a later seed, or another node's,
     * finds the same one
     */
    private fun photoIdOf(key: ByteArray) = PhotoId(UUID.nameUUIDFromBytes(key).toKotlinUuid())
}
