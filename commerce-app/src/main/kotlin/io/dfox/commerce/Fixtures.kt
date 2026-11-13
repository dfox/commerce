package io.dfox.commerce

import io.dfox.commerce.domain.catalog.published.ProductTextInput

/**
 * A product to seed. It has no ID of its own, since the catalog chooses one when it's seeded, to
 * keep it with any other product with the same SKU.
 */
class FixtureProduct(
    val sku: String,
    val name: String,
    val description: String,
    val spanishName: String,
    val spanishDescription: String,
    val priceMinorUnits: Long
) {
    val texts: Map<String, ProductTextInput>
        get() = mapOf(
            "en" to ProductTextInput(name, description),
            "es" to ProductTextInput(spanishName, spanishDescription)
        )
}

/** Products to seed, and the stock each starts with. A product with no stock listed has none. */
class Seed(val products: List<FixtureProduct>, val stockBySku: Map<String, Int>) {
    operator fun plus(other: Seed) = Seed(products + other.products, stockBySku + other.stockBySku)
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

    val seed: Seed
        get() = Seed(products, stockBySku)
}
