package io.dfox.commerce

import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Cart
import io.dfox.commerce.domain.CartRepository
import io.dfox.commerce.domain.InMemoryCartRepository
import io.dfox.commerce.domain.InMemoryInventoryRepository
import io.dfox.commerce.domain.InMemoryProductRepository
import io.dfox.commerce.domain.InventoryRepository
import io.dfox.commerce.domain.Product
import io.dfox.commerce.domain.ProductRepository
import io.dfox.commerce.domain.now
import io.dfox.commerce.service.AdminService
import io.dfox.commerce.service.CartService
import io.dfox.commerce.service.CheckoutService
import kotlinx.coroutines.runBlocking
import kotlin.uuid.Uuid

open class Dependencies(
    val cartRepository: CartRepository = InMemoryCartRepository(),
    val productRepository: ProductRepository = InMemoryProductRepository(),
    val inventoryRepository: InventoryRepository = InMemoryInventoryRepository()
) {
    val cartService = CartService(
        cartRepository,
        productRepository,
        inventoryRepository
    )

    val checkoutService = CheckoutService(
        cartRepository,
        productRepository,
        inventoryRepository
    )

    val adminService = AdminService(
        productRepository,
        inventoryRepository
    )

    init {
        val cartId = Uuid.parse("9044d7c4-7bea-4370-b9a5-cb6461b67ca2")

        runBlocking {
            Fixtures.products.forEach { product ->
                val created = Product.create(
                    product.id,
                    product.sku,
                    product.name,
                    product.description,
                    product.priceMinorUnits,
                    now()
                ).unwrap()
                productRepository.save(created).unwrap()
                Fixtures.stockBySku[product.sku]?.let { quantity ->
                    inventoryRepository.receive(product.id, quantity, now()).unwrap()
                }
            }

            cartRepository.save(Cart.create(cartId, now())).unwrap()
        }
    }
}
