package io.dfox.commerce

import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.Product
import kotlin.uuid.Uuid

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
        Product(
            Uuid.random(),
            "KIT-1001",
            "Ceramic Pour-Over Coffee Dripper",
            "Hand-glazed two-cup dripper with a spiral-ribbed interior for an even extraction.",
            Money.usd(2800)
        ),
        Product(
            Uuid.random(),
            "KIT-1002",
            "Stainless Steel Insulated Water Bottle",
            "Double-walled 750 ml bottle that keeps drinks cold for 24 hours or hot for 12.",
            Money.usd(3200)
        ),
        Product(
            Uuid.random(),
            "KIT-1003",
            "Acacia Wood Cutting Board",
            "Reversible 45 x 30 cm board with a juice groove and built-in side handles.",
            Money.usd(4500)
        ),
        Product(
            Uuid.random(),
            "KIT-1004",
            "Enameled Cast Iron Dutch Oven",
            "5.5 litre pot with a tight-fitting lid, oven safe to 260 °C and suitable for all hobs.",
            Money.usd(12900)
        ),
        Product(
            Uuid.random(),
            "HOM-2001",
            "Stonewashed Linen Throw Blanket",
            "Soft, breathable 130 x 170 cm throw woven from European flax, with a fringed edge.",
            Money.usd(8900)
        ),
        Product(
            Uuid.random(),
            "HOM-2002",
            "Soy Wax Scented Candle",
            "Hand-poured cedar and bergamot candle with a cotton wick and a 45-hour burn time.",
            Money.usd(1800)
        ),
        Product(
            Uuid.random(),
            "HOM-2003",
            "Dimmable LED Desk Lamp",
            "Adjustable aluminium lamp with five brightness levels and a USB-C charging port.",
            Money.usd(5900)
        ),
        Product(
            Uuid.random(),
            "OFF-3001",
            "Dotted Hardcover Notebook",
            "A5 notebook with 192 pages of 100 gsm paper, a lay-flat binding and a ribbon marker.",
            Money.usd(1600)
        ),
        Product(
            Uuid.random(),
            "OFF-3002",
            "Wool Felt Laptop Sleeve",
            "Slim padded sleeve with a magnetic closure and a front pocket, fits 13-inch laptops.",
            Money.usd(3400)
        ),
        Product(
            Uuid.random(),
            "OUT-4001",
            "Waxed Canvas Weekender Bag",
            "Water-resistant 40 litre bag with leather handles and a separate shoe compartment.",
            Money.usd(14900)
        ),
        Product(
            Uuid.random(),
            "OUT-4002",
            "Lightweight Packable Rain Jacket",
            "Waterproof, breathable shell with taped seams that folds away into its own pocket.",
            Money.usd(7900)
        ),
        Product(
            Uuid.random(),
            "OUT-4003",
            "Merino Wool Hiking Socks",
            "Cushioned mid-calf socks with arch support and naturally odor-resistant yarn.",
            Money.usd(1999)
        )
    )
}
