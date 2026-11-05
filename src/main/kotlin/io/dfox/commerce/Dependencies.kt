package io.dfox.commerce

import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Cart
import io.dfox.commerce.domain.CartRepository
import io.dfox.commerce.domain.InMemoryCartRepository
import io.dfox.commerce.domain.InMemoryProductRepository
import io.dfox.commerce.domain.Product
import io.dfox.commerce.domain.ProductRepository
import io.dfox.commerce.domain.now
import io.dfox.commerce.service.CartService
import kotlinx.coroutines.runBlocking
import kotlin.uuid.Uuid

open class Dependencies(
    val cartRepository: CartRepository = InMemoryCartRepository(),
    val productRepository: ProductRepository = InMemoryProductRepository()
) {
    val cartService = CartService(
        cartRepository,
        productRepository
    )

    init {
        val cartId = Uuid.parse("9044d7c4-7bea-4370-b9a5-cb6461b67ca2")
        val cartCreated = Cart.create(cartId, now())
        val initialCart = Cart.applyCreate(cartCreated)

         val product1 = Product(
            Uuid.random(),
            "KIT-1001",
            "Ceramic Pour-Over Coffee Dripper",
            "Hand-glazed two-cup dripper with a spiral-ribbed interior for an even extraction."
        )
        val itemAdded1 = initialCart.addItem(product1.id, 1, now()).unwrap()

        val product2 = Product(
            Uuid.random(),
            "KIT-1002",
            "Stainless Steel Insulated Water Bottle",
            "Double-walled 750 ml bottle that keeps drinks cold for 24 hours or hot for 12."
        )
        val itemAdded2 = initialCart
            .applyEvent(itemAdded1)
            .addItem(product2.id, 2, now())
            .unwrap()

        val otherProducts = listOf(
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

        runBlocking {
            productRepository.save(product1)
            productRepository.save(product2)
            otherProducts.forEach { productRepository.save(it) }

            cartRepository.save(cartCreated).unwrap()
            cartRepository.save(itemAdded1).unwrap()
            cartRepository.save(itemAdded2).unwrap()
        }
    }
}
