package io.dfox.commerce.domain.sales.order

import io.dfox.commerce.domain.sales.published.ReturnId
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.DomainError
import io.dfox.commerce.domain.catalog.published.ProductId

/** Why an order refused a command */
sealed interface OrderError : DomainError

/**
 * A return named no items.
 *
 * @property orderId the order's ID
 */
data class NothingToReturn(val orderId: OrderId): OrderError

/**
 * A return's quantity must be at least one.
 *
 * @property productId the product
 * @property quantity the quantity asked for
 */
data class InvalidReturnQuantity(val productId: ProductId, val quantity: Int): OrderError

/**
 * A return named a product the order didn't buy.
 *
 * @property productId the product
 */
data class ProductNotInOrder(val productId: ProductId): OrderError

/**
 * A return asked for more of a product than can still come back.
 *
 * @property productId the product
 * @property returnable how many can still come back
 * @property requested how many were asked for, which is more than [returnable]
 */
data class ReturnExceedsPurchase(
    val productId: ProductId,
    val returnable: Int,
    val requested: Int
): OrderError

/**
 * The return was started already, with the same items, as when its request is sent again.
 *
 * @property returnId the return
 */
data class ReturnAlreadyStarted(val returnId: ReturnId): OrderError

/**
 * The request that started the return was sent again with other items.
 *
 * @property returnId the return
 */
data class ReturnRequestReused(val returnId: ReturnId): OrderError

/**
 * The order has no such return.
 *
 * @property returnId the return
 */
data class ReturnNotFound(val returnId: ReturnId): OrderError

/**
 * The return isn't at the step that this one follows, such as recording a refund before
 * restocking.
 *
 * @property returnId the return
 * @property status the step it's at
 */
data class UnexpectedReturnStatus(val returnId: ReturnId, val status: ReturnStatus): OrderError
