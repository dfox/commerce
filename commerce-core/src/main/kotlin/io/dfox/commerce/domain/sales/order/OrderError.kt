package io.dfox.commerce.domain.sales.order

import io.dfox.commerce.domain.sales.published.ReturnId
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.DomainError
import io.dfox.commerce.domain.catalog.published.ProductId

sealed interface OrderError : DomainError

data class NothingToReturn(val orderId: OrderId): OrderError

data class InvalidReturnQuantity(val productId: ProductId, val quantity: Int): OrderError

data class ProductNotInOrder(val productId: ProductId): OrderError

/** [returnable] is how many of the product can still come back, which [requested] is more than */
data class ReturnExceedsPurchase(
    val productId: ProductId,
    val returnable: Int,
    val requested: Int
): OrderError

/** The return was started already, with the same items, as when its request is sent again */
data class ReturnAlreadyStarted(val returnId: ReturnId): OrderError

/** The request that started the return was sent again with other items */
data class ReturnRequestReused(val returnId: ReturnId): OrderError

data class ReturnNotFound(val returnId: ReturnId): OrderError

/** The return isn't at the step that this one follows, such as recording a refund before restocking */
data class UnexpectedReturnStatus(val returnId: ReturnId, val status: ReturnStatus): OrderError
