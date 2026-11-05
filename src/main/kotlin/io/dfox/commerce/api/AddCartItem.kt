package io.dfox.commerce.api

import kotlin.uuid.Uuid

data class AddCartItem(
    val productId: Uuid,
    val quantity: Int
)
