package io.dfox.commerce.infrastructure.avro

import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.shopper.ShopperCartChanged
import io.dfox.commerce.domain.sales.shopper.ShopperCreated
import io.dfox.commerce.domain.sales.shopper.ShopperEvent
import io.dfox.commerce.domain.sales.shopper.ShopperId
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import org.apache.avro.specific.SpecificRecord
import io.dfox.commerce.avro.shoppers.ShopperCartChanged as AvroShopperCartChanged
import io.dfox.commerce.avro.shoppers.ShopperCreated as AvroShopperCreated

/** The mapping for a shopper's events */
object ShopperAvro : AvroMapping<ShopperEvent> {

    override fun toAvro(event: ShopperEvent): SpecificRecord =
        when (event) {
            is ShopperCreated -> AvroShopperCreated.newBuilder()
                .setShopperId(event.id.value.toAvro())
                .setCreatedAt(event.createdAt.toAvro())
                .setCartId(event.cartId.value.toAvro())
                .build()
            is ShopperCartChanged -> AvroShopperCartChanged.newBuilder()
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
                    cartId = CartId(record.cartId.toUuid())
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
            else -> unknown(record)
        }
}
