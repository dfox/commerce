package io.dfox.commerce.infrastructure.avro

import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.sales.cart.CartCheckedOut
import io.dfox.commerce.domain.sales.cart.CartCheckoutEnded
import io.dfox.commerce.domain.sales.cart.CartCheckoutStarted
import io.dfox.commerce.domain.sales.cart.CartCreated
import io.dfox.commerce.domain.sales.cart.CartEvent
import io.dfox.commerce.domain.sales.cart.CartExpired
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.cart.CartItemAdded
import io.dfox.commerce.domain.sales.cart.CartItemProductVersionChanged
import io.dfox.commerce.domain.sales.cart.CartItemQuantityUpdated
import io.dfox.commerce.domain.sales.cart.CartItemRemoved
import io.dfox.commerce.domain.sales.cart.CartItemsMerged
import io.dfox.commerce.domain.sales.cart.CartMerged
import io.dfox.commerce.domain.sales.cart.CartOwnerChanged
import io.dfox.commerce.domain.sales.cart.MergedItem
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.sales.shopper.ShopperId
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import org.apache.avro.specific.SpecificRecord
import io.dfox.commerce.avro.carts.CartCheckedOut as AvroCartCheckedOut
import io.dfox.commerce.avro.carts.CartCheckoutEnded as AvroCartCheckoutEnded
import io.dfox.commerce.avro.carts.CartCheckoutStarted as AvroCartCheckoutStarted
import io.dfox.commerce.avro.carts.CartCreated as AvroCartCreated
import io.dfox.commerce.avro.carts.CartExpired as AvroCartExpired
import io.dfox.commerce.avro.carts.CartItemAdded as AvroCartItemAdded
import io.dfox.commerce.avro.carts.CartItemProductVersionChanged as AvroCartItemProductVersionChanged
import io.dfox.commerce.avro.carts.CartItemQuantityUpdated as AvroCartItemQuantityUpdated
import io.dfox.commerce.avro.carts.CartItemRemoved as AvroCartItemRemoved
import io.dfox.commerce.avro.carts.CartItemsMerged as AvroCartItemsMerged
import io.dfox.commerce.avro.carts.CartMerged as AvroCartMerged
import io.dfox.commerce.avro.carts.CartOwnerChanged as AvroCartOwnerChanged
import io.dfox.commerce.avro.carts.MergedItem as AvroMergedItem

/** The mapping for a cart's events */
object CartAvro : AvroMapping<CartEvent> {

    override fun toAvro(event: CartEvent): SpecificRecord =
        when (event) {
            is CartCreated -> AvroCartCreated.newBuilder()
                .setCartId(event.id.value.toAvro())
                .setCreatedAt(event.createdAt.toAvro())
                .setOwner(event.owner.value.toAvro())
                .build()
            is CartItemAdded -> AvroCartItemAdded.newBuilder()
                .setCartId(event.id.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setProductId(event.productId.value.toAvro())
                .setProductVersion(event.productVersion)
                .setQuantity(event.quantity)
                .build()
            is CartItemQuantityUpdated -> AvroCartItemQuantityUpdated.newBuilder()
                .setCartId(event.id.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setProductId(event.productId.value.toAvro())
                .setQuantity(event.quantity)
                .build()
            is CartItemProductVersionChanged -> AvroCartItemProductVersionChanged.newBuilder()
                .setCartId(event.id.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setProductId(event.productId.value.toAvro())
                .setProductVersion(event.productVersion)
                .build()
            is CartItemRemoved -> AvroCartItemRemoved.newBuilder()
                .setCartId(event.id.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setProductId(event.productId.value.toAvro())
                .build()
            is CartCheckoutStarted -> AvroCartCheckoutStarted.newBuilder()
                .setCartId(event.id.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setCheckoutId(event.checkoutId.value.toAvro())
                .build()
            is CartCheckoutEnded -> AvroCartCheckoutEnded.newBuilder()
                .setCartId(event.id.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setCheckoutId(event.checkoutId.value.toAvro())
                .build()
            is CartCheckedOut -> AvroCartCheckedOut.newBuilder()
                .setCartId(event.id.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setCheckoutId(event.checkoutId.value.toAvro())
                .build()
            is CartExpired -> AvroCartExpired.newBuilder()
                .setCartId(event.id.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .build()
            is CartOwnerChanged -> AvroCartOwnerChanged.newBuilder()
                .setCartId(event.id.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setOwner(event.owner.value.toAvro())
                .build()
            is CartItemsMerged -> AvroCartItemsMerged.newBuilder()
                .setCartId(event.id.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setFrom(event.from.value.toAvro())
                .setItems(event.items.map { item ->
                    AvroMergedItem.newBuilder()
                        .setProductId(item.productId.value.toAvro())
                        .setProductVersion(item.productVersion)
                        .setQuantity(item.quantity)
                        .build()
                })
                .build()
            is CartMerged -> AvroCartMerged.newBuilder()
                .setCartId(event.id.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setInto(event.into.value.toAvro())
                .build()
        }

    override fun fromAvro(record: Any): Result<CartEvent, EventDecodeFailed> =
        when (record) {
            is AvroCartCreated -> Ok(
                CartCreated(
                    id = CartId(record.cartId.toUuid()),
                    owner = ShopperId(record.owner.toUuid()),
                    createdAt = record.createdAt.toInstant()
                )
            )
            is AvroCartItemAdded -> Ok(
                CartItemAdded(
                    id = CartId(record.cartId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    productId = ProductId(record.productId.toUuid()),
                    productVersion = record.productVersion,
                    quantity = record.quantity
                )
            )
            is AvroCartItemQuantityUpdated -> Ok(
                CartItemQuantityUpdated(
                    id = CartId(record.cartId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    productId = ProductId(record.productId.toUuid()),
                    quantity = record.quantity
                )
            )
            is AvroCartItemProductVersionChanged -> Ok(
                CartItemProductVersionChanged(
                    id = CartId(record.cartId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    productId = ProductId(record.productId.toUuid()),
                    productVersion = record.productVersion
                )
            )
            is AvroCartItemRemoved -> Ok(
                CartItemRemoved(
                    id = CartId(record.cartId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    productId = ProductId(record.productId.toUuid())
                )
            )
            is AvroCartCheckoutStarted -> Ok(
                CartCheckoutStarted(
                    id = CartId(record.cartId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    checkoutId = CheckoutId(record.checkoutId.toUuid())
                )
            )
            is AvroCartCheckoutEnded -> Ok(
                CartCheckoutEnded(
                    id = CartId(record.cartId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    checkoutId = CheckoutId(record.checkoutId.toUuid())
                )
            )
            is AvroCartCheckedOut -> Ok(
                CartCheckedOut(
                    id = CartId(record.cartId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    checkoutId = CheckoutId(record.checkoutId.toUuid())
                )
            )
            is AvroCartExpired -> Ok(
                CartExpired(
                    id = CartId(record.cartId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant()
                )
            )
            is AvroCartOwnerChanged -> Ok(
                CartOwnerChanged(
                    id = CartId(record.cartId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    owner = ShopperId(record.owner.toUuid())
                )
            )
            is AvroCartItemsMerged -> Ok(
                CartItemsMerged(
                    id = CartId(record.cartId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    from = CartId(record.from.toUuid()),
                    items = record.items.map { item ->
                        MergedItem(ProductId(item.productId.toUuid()), item.productVersion, item.quantity)
                    }
                )
            )
            is AvroCartMerged -> Ok(
                CartMerged(
                    id = CartId(record.cartId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    into = CartId(record.into.toUuid())
                )
            )
            else -> unknown(record)
        }
}
