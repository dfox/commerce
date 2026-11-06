package io.dfox.commerce

import kotlin.uuid.Uuid

/** A product to seed. Its ID is random per JVM. */
class FixtureProduct(
    val sku: String,
    val name: String,
    val description: String,
    val priceMinorUnits: Long,
    val id: Uuid = Uuid.random()
)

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
            2800
        ),
        FixtureProduct(
            "KIT-1002",
            "Stainless Steel Insulated Water Bottle",
            "Double-walled 750 ml bottle that keeps drinks cold for 24 hours or hot for 12.",
            3200
        ),
        FixtureProduct(
            "KIT-1003",
            "Acacia Wood Cutting Board",
            "Reversible 45 x 30 cm board with a juice groove and built-in side handles.",
            4500
        ),
        FixtureProduct(
            "KIT-1004",
            "Enameled Cast Iron Dutch Oven",
            "5.5 litre pot with a tight-fitting lid, oven safe to 260 °C and suitable for all hobs.",
            12900
        ),
        FixtureProduct(
            "HOM-2001",
            "Stonewashed Linen Throw Blanket",
            "Soft, breathable 130 x 170 cm throw woven from European flax, with a fringed edge.",
            8900
        ),
        FixtureProduct(
            "HOM-2002",
            "Soy Wax Scented Candle",
            "Hand-poured cedar and bergamot candle with a cotton wick and a 45-hour burn time.",
            1800
        ),
        FixtureProduct(
            "HOM-2003",
            "Dimmable LED Desk Lamp",
            "Adjustable aluminium lamp with five brightness levels and a USB-C charging port.",
            5900
        ),
        FixtureProduct(
            "OFF-3001",
            "Dotted Hardcover Notebook",
            "A5 notebook with 192 pages of 100 gsm paper, a lay-flat binding and a ribbon marker.",
            1600
        ),
        FixtureProduct(
            "OFF-3002",
            "Wool Felt Laptop Sleeve",
            "Slim padded sleeve with a magnetic closure and a front pocket, fits 13-inch laptops.",
            3400
        ),
        FixtureProduct(
            "OUT-4001",
            "Waxed Canvas Weekender Bag",
            "Water-resistant 40 litre bag with leather handles and a separate shoe compartment.",
            14900
        ),
        FixtureProduct(
            "OUT-4002",
            "Lightweight Packable Rain Jacket",
            "Waterproof, breathable shell with taped seams that folds away into its own pocket.",
            7900
        ),
        FixtureProduct(
            "OUT-4003",
            "Merino Wool Hiking Socks",
            "Cushioned mid-calf socks with arch support and naturally odor-resistant yarn.",
            1999
        )
    )
}
