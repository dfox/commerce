package io.dfox.commerce

import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Cart
import io.dfox.commerce.domain.CartRepository
import io.dfox.commerce.domain.InMemoryCartRepository
import io.dfox.commerce.domain.InMemoryProductRepository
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

        runBlocking {
            Fixtures.products.forEach { productRepository.save(it) }

            cartRepository.save(Cart.create(cartId, now())).unwrap()
        }
    }
}
