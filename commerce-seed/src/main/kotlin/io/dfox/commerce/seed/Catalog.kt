package io.dfox.commerce.seed

import io.dfox.commerce.domain.catalog.published.ProductTextInput
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue

/**
 * The catalog a running server seeds as well as the small shop, so that search has a few hundred
 * products to look through. It's read from `catalog.json`, which lists base products, many in a
 * few variants, such as a mug in six glazes. Each variant is seeded as a product of its own, with
 * the base's SKU, name and price followed by its own, and the base's photo. They're in a family
 * with the base's own name, which the shop lists once.
 * Tests don't seed it, so they start quickly.
 */
object Catalog {
    /**
     * What `catalog.json` holds.
     *
     * @property products its base products
     * @property featured the SKUs the home page's showcase starts with, in order
     */
    internal data class CatalogFile(val products: List<CatalogProduct>, val featured: List<String> = emptyList())

    /**
     * A base product, as `catalog.json` lists it.
     *
     * @property sku its SKU, which its variants' start with
     * @property name its name in English
     * @property description its description in English
     * @property spanishName its name in Spanish
     * @property spanishDescription its description in Spanish
     * @property priceMinorUnits its price in cents
     * @property stock the stock it starts with, for a product with no variants, or null for none
     * @property variantAttributes the keys of the attributes that a variant's name gives values for, in
     * order, so a name such as "White, Size S" is a color then a size, which is "S" without its
     * attribute's name. Every base with variants has at least one, since they're in a family that
     * differs by them.
     * @property variants its variants, which are each seeded as a product
     */
    internal data class CatalogProduct(
        val sku: String,
        val name: String,
        val description: String,
        val spanishName: String,
        val spanishDescription: String,
        val priceMinorUnits: Long,
        val stock: Int? = null,
        val variantAttributes: List<String> = emptyList(),
        val variants: List<CatalogVariant> = emptyList()
    )

    /**
     * A variant of a base product, as `catalog.json` lists it.
     *
     * @property sku what follows the base's SKU in its own
     * @property name what follows the base's name in English, which gives its values
     * @property spanishName what follows the base's name in Spanish
     * @property priceMinorUnits its price in cents, or null where it costs what its base does
     * @property stock the stock it starts with, or null for none
     */
    internal data class CatalogVariant(
        val sku: String,
        val name: String,
        val spanishName: String,
        val priceMinorUnits: Long? = null,
        val stock: Int? = null
    )

    private const val RESOURCE = "/catalog.json"

    /**
     * Reads every product in the catalog.
     *
     * @return the products, with the stock each starts with, the showcase's and the families
     * @throws IllegalStateException if the resource is missing, since it's part of the build
     */
    fun load(): Seed {
        val json = Catalog::class.java.getResourceAsStream(RESOURCE)
            ?: throw IllegalStateException("$RESOURCE isn't on the classpath")
        val file = json.use { jacksonObjectMapper().readValue<CatalogFile>(it) }
        val products = file.products.flatMap { base -> productsOf(base) }
        return Seed(
            products = products.map { (product, _) -> product },
            stockBySku = products.mapNotNull { (product, stock) -> stock?.let { product.sku to it } }.toMap(),
            featuredSkus = file.featured,
            families = file.products.filter { it.variants.isNotEmpty() }.map { base -> familyOf(base) }
        )
    }

    /** The family of [base]'s variants */
    private fun familyOf(base: CatalogProduct): FixtureFamily =
        FixtureFamily(
            sku = base.sku,
            texts = mapOf(
                "en" to ProductTextInput(base.name, base.description),
                "es" to ProductTextInput(base.spanishName, base.spanishDescription)
            ),
            attributeKeys = base.variantAttributes,
            productSkus = base.variants.map { variant -> skuOf(base, variant) }
        )

    /** The SKU of [base]'s [variant], which is the base's followed by the variant's */
    private fun skuOf(base: CatalogProduct, variant: CatalogVariant) = "${base.sku}-${variant.sku}"

    /** [base] as it's sold: itself if it has no variants, or else one product for each variant */
    private fun productsOf(base: CatalogProduct): List<Pair<FixtureProduct, Int?>> =
        if (base.variants.isEmpty()) {
            listOf(
                FixtureProduct(
                    sku = base.sku,
                    name = base.name,
                    description = base.description,
                    spanishName = base.spanishName,
                    spanishDescription = base.spanishDescription,
                    priceMinorUnits = base.priceMinorUnits
                ) to base.stock
            )
        }
        else {
            base.variants.map { variant ->
                FixtureProduct(
                    sku = skuOf(base, variant),
                    name = "${base.name}, ${variant.name}",
                    description = base.description,
                    spanishName = "${base.spanishName}, ${variant.spanishName}",
                    spanishDescription = base.spanishDescription,
                    priceMinorUnits = variant.priceMinorUnits ?: base.priceMinorUnits,
                    attributes = attributesOf(base, variant)
                ) to variant.stock
            }
        }

    /**
     * The values [variant]'s name gives for [base]'s variant attributes. It throws an
     * [IllegalStateException] if there are none, or the name has a different number of parts, since the
     * catalog is part of the build.
     */
    private fun attributesOf(base: CatalogProduct, variant: CatalogVariant): Map<String, List<String>> {
        if (base.variantAttributes.isEmpty()) {
            throw IllegalStateException("${base.sku} doesn't say what its variants differ by")
        }
        val parts = variant.name.split(", ")
        if (parts.size != base.variantAttributes.size) {
            throw IllegalStateException("${base.sku}-${variant.sku} doesn't name a value for each of ${base.variantAttributes}")
        }
        return base.variantAttributes.zip(parts) { key, part ->
            // A name says "Size S", but beside its attribute's name the value is just "S"
            key to listOf(part.removePrefix("${Fixtures.attribute(key).name} "))
        }.toMap()
    }
}
