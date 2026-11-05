package io.dfox.commerce

import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Cart
import io.dfox.commerce.domain.CartRepository
import io.dfox.commerce.domain.InMemoryCartRepository
import io.dfox.commerce.domain.now
import io.dfox.commerce.service.CartService
import kotlinx.coroutines.runBlocking
import kotlin.uuid.Uuid

open class Dependencies(
    val cartRepository: CartRepository = InMemoryCartRepository()
) {

    val cartService = CartService(cartRepository)

    init {
        val cartId = Uuid.parse("9044d7c4-7bea-4370-b9a5-cb6461b67ca2")
        val cartCreated = Cart.create(cartId, now())
        val initialCart = Cart.applyCreate(cartCreated)
        val itemAdded1 = initialCart.addItem(Uuid.random(), 1, now()).unwrap()
        val itemAdded2 = initialCart
            .applyEvent(itemAdded1)
            .addItem(Uuid.random(), 2, now())
            .unwrap()

        runBlocking {
            cartRepository.save(cartCreated).unwrap()
            cartRepository.save(itemAdded1).unwrap()
            cartRepository.save(itemAdded2).unwrap()
        }
    }
}
