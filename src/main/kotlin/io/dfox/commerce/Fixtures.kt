package io.dfox.commerce

import io.dfox.commerce.domain.Product
import kotlin.uuid.Uuid

object Fixtures {
    val products = listOf(
        Product(
            Uuid.random(),
            "KIT-1001",
            "Ceramic Pour-Over Coffee Dripper",
            "Hand-glazed two-cup dripper with a spiral-ribbed interior for an even extraction."
        ),
        Product(
            Uuid.random(),
            "KIT-1002",
            "Stainless Steel Insulated Water Bottle",
            "Double-walled 750 ml bottle that keeps drinks cold for 24 hours or hot for 12."
        ),
        Product(
            Uuid.random(),
            "KIT-1003",
            "Acacia Wood Cutting Board",
            "Reversible 45 x 30 cm board with a juice groove and built-in side handles."
        ),
        Product(
            Uuid.random(),
            "KIT-1004",
            "Enameled Cast Iron Dutch Oven",
            "5.5 litre pot with a tight-fitting lid, oven safe to 260 °C and suitable for all hobs."
        ),
        Product(
            Uuid.random(),
            "HOM-2001",
            "Stonewashed Linen Throw Blanket",
            "Soft, breathable 130 x 170 cm throw woven from European flax, with a fringed edge."
        ),
        Product(
            Uuid.random(),
            "HOM-2002",
            "Soy Wax Scented Candle",
            "Hand-poured cedar and bergamot candle with a cotton wick and a 45-hour burn time."
        ),
        Product(
            Uuid.random(),
            "HOM-2003",
            "Dimmable LED Desk Lamp",
            "Adjustable aluminium lamp with five brightness levels and a USB-C charging port."
        ),
        Product(
            Uuid.random(),
            "OFF-3001",
            "Dotted Hardcover Notebook",
            "A5 notebook with 192 pages of 100 gsm paper, a lay-flat binding and a ribbon marker."
        ),
        Product(
            Uuid.random(),
            "OFF-3002",
            "Wool Felt Laptop Sleeve",
            "Slim padded sleeve with a magnetic closure and a front pocket, fits 13-inch laptops."
        ),
        Product(
            Uuid.random(),
            "OUT-4001",
            "Waxed Canvas Weekender Bag",
            "Water-resistant 40 litre bag with leather handles and a separate shoe compartment."
        ),
        Product(
            Uuid.random(),
            "OUT-4002",
            "Lightweight Packable Rain Jacket",
            "Waterproof, breathable shell with taped seams that folds away into its own pocket."
        ),
        Product(
            Uuid.random(),
            "OUT-4003",
            "Merino Wool Hiking Socks",
            "Cushioned mid-calf socks with arch support and naturally odor-resistant yarn."
        )
    )
}
