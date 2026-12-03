package io.dfox.commerce.infrastructure.avro

import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.sales.cart.Cart
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.sales.shopper.ShopperId
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import org.apache.avro.specific.SpecificRecord
import io.dfox.commerce.avro.stored.Cart as AvroCart
import io.dfox.commerce.avro.stored.CartItem as AvroCartItem

/** The mapping for a cart's current state */
object StoredCartAvro : StoredMapping<Cart> {

    override fun toAvro(value: Cart): SpecificRecord =
        AvroCart.newBuilder()
            .setCartId(value.id.value.toAvro())
            .setOwner(value.owner.value.toAvro())
            .setVersion(value.version)
            .setItems(value.items.map { item ->
                AvroCartItem.newBuilder()
                    .setProductId(item.productId.value.toAvro())
                    .setProductVersion(item.productVersion)
                    .setQuantity(item.quantity)
                    .setUpdatedAt(item.updatedAt.toAvro())
                    .build()
            })
            .setCheckoutId(value.checkoutId?.value?.toAvro())
            .setUpdatedAt(value.updatedAt.toAvro())
            .setMergedFrom(value.mergedFrom.map { it.value.toAvro() })
            .build()

    override fun fromAvro(record: Any): Result<Cart, EventDecodeFailed> =
        when (record) {
            is AvroCart -> Ok(
                Cart.restore(
                    id = CartId(record.cartId.toUuid()),
                    owner = ShopperId(record.owner.toUuid()),
                    version = record.version,
                    items = record.items.map { item ->
                        Cart.StoredItem(
                            productId = ProductId(item.productId.toUuid()),
                            productVersion = item.productVersion,
                            quantity = item.quantity,
                            updatedAt = item.updatedAt.toInstant()
                        )
                    },
                    updatedAt = record.updatedAt.toInstant(),
                    checkoutId = record.checkoutId?.let { CheckoutId(it.toUuid()) },
                    mergedFrom = record.mergedFrom.map { CartId(it.toUuid()) }.toSet()
                )
            )
            else -> unknown(record)
        }
}
