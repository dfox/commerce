package io.dfox.commerce.seed

import io.dfox.commerce.domain.catalog.family.ProductFamilyId
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.published.PhotoId
import io.dfox.commerce.domain.catalog.published.ProductTextInput
import java.util.*
import kotlin.uuid.toKotlinUuid

/**
 * An attribute to seed. Its ID comes from [key], so a later start, or another node, seeding it again
 * finds it's there already, as a product is found by its SKU.
 *
 * @property key what seed products name it by
 * @property name its name in English
 * @property spanishName its name in Spanish
 */
class FixtureAttribute(val key: String, val name: String, val spanishName: String) {
    /** Its ID, which comes from [key] */
    val id: AttributeId
        get() = AttributeId(UUID.nameUUIDFromBytes("attribute:$key".toByteArray()).toKotlinUuid())

    /** Its name in each language, by language tag */
    val names: Map<String, String>
        get() = mapOf("en" to name, "es" to spanishName)
}

/**
 * A product to seed. It has no ID of its own, since the catalog chooses one when it's seeded, to
 * keep it with any other product with the same SKU. Every product is in the department its SKU starts
 * with as well. Its photo is a placeholder drawn from its SKU by [PlaceholderPhotos].
 *
 * @property sku the code the shop will know it by
 * @property name its name in English
 * @property description its description in English
 * @property spanishName its name in Spanish
 * @property spanishDescription its description in Spanish
 * @property priceMinorUnits its price in cents
 * @param attributes its values by each attribute's key
 */
class FixtureProduct(
    val sku: String,
    val name: String,
    val description: String,
    val spanishName: String,
    val spanishDescription: String,
    val priceMinorUnits: Long,
    private val attributes: Map<String, List<String>> = emptyMap()
) {
    /** Its text in each language, by language tag */
    val texts: Map<String, ProductTextInput>
        get() = mapOf(
            "en" to ProductTextInput(name, description),
            "es" to ProductTextInput(spanishName, spanishDescription)
        )

    /** Its values by each attribute's ID, with its department */
    val attributeValues: Map<AttributeId, List<String>>
        get() {
            val department = Fixtures.departments[sku.substringBefore('-')]
            val byKey = attributes + listOfNotNull(department?.let { Fixtures.DEPARTMENT to listOf(it) })
            return byKey.mapKeys { (key, _) -> Fixtures.attribute(key).id }
        }
}

/**
 * A family to seed. Its ID comes from [sku], so a later start, or another node, finds it there
 * already, as it does an attribute.
 *
 * @property sku what its products' SKUs start with
 * @property texts its text in each language, by language tag
 * @property attributeKeys the keys of the attributes its products differ by
 * @property productSkus its products' SKUs
 */
class FixtureFamily(
    val sku: String,
    val texts: Map<String, ProductTextInput>,
    val attributeKeys: List<String>,
    val productSkus: List<String>
) {
    /** Its ID, which comes from [sku] */
    val id: ProductFamilyId
        get() = ProductFamilyId(UUID.nameUUIDFromBytes("family:$sku".toByteArray()).toKotlinUuid())

    /** The IDs of the attributes its products differ by */
    val attributes: List<AttributeId>
        get() = attributeKeys.map { key -> Fixtures.attribute(key).id }
}

/**
 * Products to seed, and the stock each starts with.
 *
 * @property products the products
 * @property stockBySku the stock each starts with, by SKU, where a product that isn't listed has none
 * @property featuredSkus the products the home page's showcase starts with, in order
 * @property families the families that some of the products are in
 */
class Seed(
    val products: List<FixtureProduct>,
    val stockBySku: Map<String, Int>,
    val featuredSkus: List<String> = emptyList(),
    val families: List<FixtureFamily> = emptyList()
) {
    /**
     * Adds another seed's products to this one's. The other seed's featured products take this one's
     * place, since together they could be more than a showcase holds.
     *
     * @param other the other seed
     * @return both seeds' products, stock and families
     */
    operator fun plus(other: Seed): Seed =
        Seed(
            products + other.products,
            stockBySku + other.stockBySku,
            other.featuredSkus.ifEmpty { featuredSkus },
            families + other.families
        )
}

/**
 * A small shop, whose few products each show one of the cases the UI handles, such as low stock or
 * none. Tests seed only these, so they're quick to start and fit on one page. A running server seeds
 * the [Catalog] as well.
 */
object Fixtures {
    /** Stock to start with. A product that isn't listed here has none, so it's out of stock. */
    val stockBySku = mapOf(
        "KIT-1001" to 25,
        "KIT-1002" to 40,
        "KIT-1003" to 15,
        "KIT-1004" to 3,
        "HOM-2001" to 12,
        "HOM-2002" to 60,
        "HOM-2003" to 2,
        "OFF-3001" to 50,
        "OFF-3002" to 1,
        "OUT-4002" to 20,
        "OUT-4003" to 35
    )

    /** The small shop's products */
    val products = listOf(
        FixtureProduct(
            sku = "KIT-1001",
            name = "Ceramic Pour-Over Coffee Dripper",
            description = "Hand-glazed two-cup dripper with a spiral-ribbed interior for an even extraction.",
            spanishName = "Cafetera de goteo de cerámica",
            spanishDescription = "Cafetera de goteo para dos tazas, esmaltada a mano, con interior estriado en espiral para una extracción uniforme.",
            priceMinorUnits = 2800
        ),
        FixtureProduct(
            sku = "KIT-1002",
            name = "Stainless Steel Insulated Water Bottle",
            description = "Double-walled 750 ml bottle that keeps drinks cold for 24 hours or hot for 12.",
            spanishName = "Botella de agua térmica de acero inoxidable",
            spanishDescription = "Botella de 750 ml de doble pared que mantiene las bebidas frías durante 24 horas o calientes durante 12.",
            priceMinorUnits = 3200
        ),
        FixtureProduct(
            sku = "KIT-1003",
            name = "Acacia Wood Cutting Board",
            description = "Reversible 45 x 30 cm board with a juice groove and built-in side handles.",
            spanishName = "Tabla de cortar de madera de acacia",
            spanishDescription = "Tabla reversible de 45 x 30 cm con ranura para jugos y asas laterales integradas.",
            priceMinorUnits = 4500
        ),
        FixtureProduct(
            sku = "KIT-1004",
            name = "Enameled Cast Iron Dutch Oven",
            description = "5.5 litre pot with a tight-fitting lid, oven safe to 260 °C and suitable for all hobs.",
            spanishName = "Olla holandesa de hierro fundido esmaltado",
            spanishDescription = "Olla de 5,5 litros con tapa hermética, apta para horno hasta 260 °C y para todo tipo de cocinas.",
            priceMinorUnits = 12900
        ),
        FixtureProduct(
            sku = "HOM-2001",
            name = "Stonewashed Linen Throw Blanket",
            description = "Soft, breathable 130 x 170 cm throw woven from European flax, with a fringed edge.",
            spanishName = "Manta de lino lavado a la piedra",
            spanishDescription = "Manta suave y transpirable de 130 x 170 cm, tejida con lino europeo y con flecos en los bordes.",
            priceMinorUnits = 8900
        ),
        FixtureProduct(
            sku = "HOM-2002",
            name = "Soy Wax Scented Candle",
            description = "Hand-poured cedar and bergamot candle with a cotton wick and a 45-hour burn time.",
            spanishName = "Vela aromática de cera de soja",
            spanishDescription = "Vela de cedro y bergamota vertida a mano, con mecha de algodón y 45 horas de duración.",
            priceMinorUnits = 1800
        ),
        FixtureProduct(
            sku = "HOM-2003",
            name = "Dimmable LED Desk Lamp",
            description = "Adjustable aluminium lamp with five brightness levels and a USB-C charging port.",
            spanishName = "Lámpara de escritorio LED regulable",
            spanishDescription = "Lámpara ajustable de aluminio con cinco niveles de brillo y puerto de carga USB-C.",
            priceMinorUnits = 5900
        ),
        FixtureProduct(
            sku = "OFF-3001",
            name = "Dotted Hardcover Notebook",
            description = "A5 notebook with 192 pages of 100 gsm paper, a lay-flat binding and a ribbon marker.",
            spanishName = "Cuaderno de tapa dura punteado",
            spanishDescription = "Cuaderno A5 de 192 páginas de papel de 100 g/m², encuadernación plana y cinta marcapáginas.",
            priceMinorUnits = 1600
        ),
        FixtureProduct(
            sku = "OFF-3002",
            name = "Wool Felt Laptop Sleeve",
            description = "Slim padded sleeve with a magnetic closure and a front pocket, fits 13-inch laptops.",
            spanishName = "Funda de fieltro de lana para portátil",
            spanishDescription = "Funda fina y acolchada con cierre magnético y bolsillo frontal, para portátiles de 13 pulgadas.",
            priceMinorUnits = 3400
        ),
        FixtureProduct(
            sku = "OUT-4001",
            name = "Waxed Canvas Weekender Bag",
            description = "Water-resistant 40 litre bag with leather handles and a separate shoe compartment.",
            spanishName = "Bolsa de viaje de lona encerada",
            spanishDescription = "Bolsa de 40 litros resistente al agua, con asas de cuero y compartimento separado para zapatos.",
            priceMinorUnits = 14900
        ),
        FixtureProduct(
            sku = "OUT-4002",
            name = "Lightweight Packable Rain Jacket",
            description = "Waterproof, breathable shell with taped seams that folds away into its own pocket.",
            spanishName = "Chubasquero ligero plegable",
            spanishDescription = "Chaqueta impermeable y transpirable con costuras selladas, que se guarda en su propio bolsillo.",
            priceMinorUnits = 7900
        ),
        FixtureProduct(
            sku = "OUT-4003",
            name = "Merino Wool Hiking Socks",
            description = "Cushioned mid-calf socks with arch support and naturally odor-resistant yarn.",
            spanishName = "Calcetines de senderismo de lana merino",
            spanishDescription = "Calcetines acolchados de media caña con soporte para el arco y fibra naturalmente antiolor.",
            priceMinorUnits = 1999
        )
    )

    /** Products in stock, so a test can add the one it finds first to a cart */
    val featuredSkus = listOf("KIT-1001", "HOM-2001", "OFF-3001")

    /** The small shop, which tests seed */
    val seed: Seed
        get() = Seed(products, stockBySku, featuredSkus)

    /** The key of the attribute every product has, from its SKU's prefix */
    const val DEPARTMENT = "department"

    /** Every attribute seed products can have, which are all seeded, whether a product has them or not */
    val attributes = listOf(
        FixtureAttribute(DEPARTMENT, name = "Department", spanishName = "Sección"),
        FixtureAttribute("color", name = "Color", spanishName = "Color"),
        FixtureAttribute("size", name = "Size", spanishName = "Talla"),
        FixtureAttribute("scent", name = "Scent", spanishName = "Aroma"),
        FixtureAttribute("finish", name = "Finish", spanishName = "Acabado"),
        FixtureAttribute("flavor", name = "Flavor", spanishName = "Sabor"),
        // What sets apart variants that are none of those, such as a jigsaw's pictures and a coffee's origins
        FixtureAttribute("style", name = "Style", spanishName = "Estilo"),
        FixtureAttribute("variety", name = "Variety", spanishName = "Variedad")
    )

    /**
     * The department each SKU's prefix is in. Values aren't translated, so a Spanish reader sees
     * these too.
     */
    val departments = mapOf(
        "KIT" to "Kitchen",
        "HOM" to "Home",
        "OFF" to "Office",
        "OUT" to "Outdoors",
        "GAR" to "Garden",
        "BAT" to "Bath",
        "PET" to "Pets",
        "TRV" to "Travel",
        "TOY" to "Toys and games",
        "APP" to "Apparel",
        "PAN" to "Pantry"
    )

    /**
     * Finds an attribute to seed.
     *
     * @param key what seed products name it by
     * @return the attribute
     * @throws IllegalArgumentException if no attribute has it, since seed data is part of the build
     */
    fun attribute(key: String): FixtureAttribute =
        attributes.find { it.key == key } ?: throw IllegalArgumentException("No seed attribute is called $key")
}
