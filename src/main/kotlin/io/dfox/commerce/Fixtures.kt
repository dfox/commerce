package io.dfox.commerce

import io.dfox.commerce.domain.Language
import io.dfox.commerce.domain.ProductText
import io.dfox.commerce.domain.ProductTranslations
import kotlin.uuid.Uuid

/** A product to seed. Its ID is random per JVM. */
class FixtureProduct(
    val sku: String,
    val name: String,
    val description: String,
    val spanishName: String,
    val spanishDescription: String,
    val priceMinorUnits: Long,
    val id: Uuid = Uuid.random()
) {
    val translations: ProductTranslations
        get() = ProductTranslations(
            mapOf(
                Language.DEFAULT to ProductText(name, description),
                Language.of("es") to ProductText(spanishName, spanishDescription)
            )
        )
}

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
            "KIT-1001",
            "Ceramic Pour-Over Coffee Dripper",
            "Hand-glazed two-cup dripper with a spiral-ribbed interior for an even extraction.",
            "Cafetera de goteo de cerámica",
            "Cafetera de goteo para dos tazas, esmaltada a mano, con interior estriado en espiral para una extracción uniforme.",
            2800
        ),
        FixtureProduct(
            "KIT-1002",
            "Stainless Steel Insulated Water Bottle",
            "Double-walled 750 ml bottle that keeps drinks cold for 24 hours or hot for 12.",
            "Botella de agua térmica de acero inoxidable",
            "Botella de 750 ml de doble pared que mantiene las bebidas frías durante 24 horas o calientes durante 12.",
            3200
        ),
        FixtureProduct(
            "KIT-1003",
            "Acacia Wood Cutting Board",
            "Reversible 45 x 30 cm board with a juice groove and built-in side handles.",
            "Tabla de cortar de madera de acacia",
            "Tabla reversible de 45 x 30 cm con ranura para jugos y asas laterales integradas.",
            4500
        ),
        FixtureProduct(
            "KIT-1004",
            "Enameled Cast Iron Dutch Oven",
            "5.5 litre pot with a tight-fitting lid, oven safe to 260 °C and suitable for all hobs.",
            "Olla holandesa de hierro fundido esmaltado",
            "Olla de 5,5 litros con tapa hermética, apta para horno hasta 260 °C y para todo tipo de cocinas.",
            12900
        ),
        FixtureProduct(
            "HOM-2001",
            "Stonewashed Linen Throw Blanket",
            "Soft, breathable 130 x 170 cm throw woven from European flax, with a fringed edge.",
            "Manta de lino lavado a la piedra",
            "Manta suave y transpirable de 130 x 170 cm, tejida con lino europeo y con flecos en los bordes.",
            8900
        ),
        FixtureProduct(
            "HOM-2002",
            "Soy Wax Scented Candle",
            "Hand-poured cedar and bergamot candle with a cotton wick and a 45-hour burn time.",
            "Vela aromática de cera de soja",
            "Vela de cedro y bergamota vertida a mano, con mecha de algodón y 45 horas de duración.",
            1800
        ),
        FixtureProduct(
            "HOM-2003",
            "Dimmable LED Desk Lamp",
            "Adjustable aluminium lamp with five brightness levels and a USB-C charging port.",
            "Lámpara de escritorio LED regulable",
            "Lámpara ajustable de aluminio con cinco niveles de brillo y puerto de carga USB-C.",
            5900
        ),
        FixtureProduct(
            "OFF-3001",
            "Dotted Hardcover Notebook",
            "A5 notebook with 192 pages of 100 gsm paper, a lay-flat binding and a ribbon marker.",
            "Cuaderno de tapa dura punteado",
            "Cuaderno A5 de 192 páginas de papel de 100 g/m², encuadernación plana y cinta marcapáginas.",
            1600
        ),
        FixtureProduct(
            "OFF-3002",
            "Wool Felt Laptop Sleeve",
            "Slim padded sleeve with a magnetic closure and a front pocket, fits 13-inch laptops.",
            "Funda de fieltro de lana para portátil",
            "Funda fina y acolchada con cierre magnético y bolsillo frontal, para portátiles de 13 pulgadas.",
            3400
        ),
        FixtureProduct(
            "OUT-4001",
            "Waxed Canvas Weekender Bag",
            "Water-resistant 40 litre bag with leather handles and a separate shoe compartment.",
            "Bolsa de viaje de lona encerada",
            "Bolsa de 40 litros resistente al agua, con asas de cuero y compartimento separado para zapatos.",
            14900
        ),
        FixtureProduct(
            "OUT-4002",
            "Lightweight Packable Rain Jacket",
            "Waterproof, breathable shell with taped seams that folds away into its own pocket.",
            "Chubasquero ligero plegable",
            "Chaqueta impermeable y transpirable con costuras selladas, que se guarda en su propio bolsillo.",
            7900
        ),
        FixtureProduct(
            "OUT-4003",
            "Merino Wool Hiking Socks",
            "Cushioned mid-calf socks with arch support and naturally odor-resistant yarn.",
            "Calcetines de senderismo de lana merino",
            "Calcetines acolchados de media caña con soporte para el arco y fibra naturalmente antiolor.",
            1999
        )
    )
}
