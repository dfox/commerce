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

        val product1 = Product(Uuid.random(), "sku123", "Widget", "A cool widget")
        val itemAdded1 = initialCart.addItem(product1.id, 1, now()).unwrap()

        val product2 = Product(Uuid.random(), "sku123", "Doohickey", "A thing that does a thing")
        val itemAdded2 = initialCart
            .applyEvent(itemAdded1)
            .addItem(product2.id, 2, now())
            .unwrap()

        runBlocking {
            productRepository.save(product1)
            productRepository.save(product2)

            cartRepository.save(cartCreated).unwrap()
            cartRepository.save(itemAdded1).unwrap()
            cartRepository.save(itemAdded2).unwrap()
        }
    }
}
