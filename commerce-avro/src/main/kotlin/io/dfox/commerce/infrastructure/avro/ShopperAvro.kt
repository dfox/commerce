package io.dfox.commerce.infrastructure.avro

import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.shopper.ShopperCartChanged
import io.dfox.commerce.domain.sales.shopper.ShopperCartMerged
import io.dfox.commerce.domain.sales.shopper.ShopperCartReceived
import io.dfox.commerce.domain.sales.shopper.ShopperCreated
import io.dfox.commerce.domain.sales.shopper.ShopperEvent
import io.dfox.commerce.domain.sales.shopper.ShopperId
import io.dfox.commerce.domain.sales.shopper.ShopperLeft
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import org.apache.avro.specific.SpecificRecord
import io.dfox.commerce.avro.shoppers.ShopperCartChanged as AvroShopperCartChanged
import io.dfox.commerce.avro.shoppers.ShopperCartMerged as AvroShopperCartMerged
import io.dfox.commerce.avro.shoppers.ShopperCartReceived as AvroShopperCartReceived
import io.dfox.commerce.avro.shoppers.ShopperCreated as AvroShopperCreated
import io.dfox.commerce.avro.shoppers.ShopperLeft as AvroShopperLeft

/** The mapping for a shopper's events */
object ShopperAvro : AvroMapping<ShopperEvent> {

    override fun toAvro(event: ShopperEvent): SpecificRecord =
        when (event) {
            is ShopperCreated -> AvroShopperCreated.newBuilder()
                .setShopperId(event.id.value.toAvro())
                .setCreatedAt(event.createdAt.toAvro())
                .setCartId(event.cartId.value.toAvro())
                .setSignedIn(event.signedIn)
                .build()
            is ShopperCartChanged -> AvroShopperCartChanged.newBuilder()
                .setShopperId(event.id.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setCartId(event.cartId.value.toAvro())
                .build()
            is ShopperCartReceived -> AvroShopperCartReceived.newBuilder()
                .setShopperId(event.id.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setCartId(event.cartId.value.toAvro())
                .setOpened(event.opened)
                .build()
            is ShopperCartMerged -> AvroShopperCartMerged.newBuilder()
                .setShopperId(event.id.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setCartId(event.cartId.value.toAvro())
                .build()
            is ShopperLeft -> AvroShopperLeft.newBuilder()
                .setShopperId(event.id.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setCartId(event.cartId.value.toAvro())
                .build()
        }

    override fun fromAvro(record: Any): Result<ShopperEvent, EventDecodeFailed> =
        when (record) {
            is AvroShopperCreated -> Ok(
                ShopperCreated(
                    id = ShopperId(record.shopperId.toUuid()),
                    createdAt = record.createdAt.toInstant(),
                    cartId = CartId(record.cartId.toUuid()),
                    signedIn = record.signedIn
                )
            )
            is AvroShopperCartChanged -> Ok(
                ShopperCartChanged(
                    id = ShopperId(record.shopperId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    cartId = CartId(record.cartId.toUuid())
                )
            )
            is AvroShopperCartReceived -> Ok(
                ShopperCartReceived(
                    id = ShopperId(record.shopperId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    cartId = CartId(record.cartId.toUuid()),
                    opened = record.opened
                )
            )
            is AvroShopperCartMerged -> Ok(
                ShopperCartMerged(
                    id = ShopperId(record.shopperId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    cartId = CartId(record.cartId.toUuid())
                )
            )
            is AvroShopperLeft -> Ok(
                ShopperLeft(
                    id = ShopperId(record.shopperId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    cartId = CartId(record.cartId.toUuid())
                )
            )
            else -> unknown(record)
        }
}
