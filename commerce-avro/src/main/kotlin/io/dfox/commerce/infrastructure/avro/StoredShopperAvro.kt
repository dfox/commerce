package io.dfox.commerce.infrastructure.avro

import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.shopper.Shopper
import io.dfox.commerce.domain.sales.shopper.ShopperId
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import org.apache.avro.specific.SpecificRecord
import io.dfox.commerce.avro.stored.Shopper as AvroShopper

/** The mapping for a shopper's current state */
object StoredShopperAvro : StoredMapping<Shopper> {

    override fun toAvro(value: Shopper): SpecificRecord =
        AvroShopper.newBuilder()
            .setShopperId(value.id.value.toAvro())
            .setVersion(value.version)
            .setCartId(value.cartId.value.toAvro())
            .setUpdatedAt(value.updatedAt.toAvro())
            .setSignedIn(value.signedIn)
            .setWaiting(value.waiting.map { it.value.toAvro() })
            .build()

    override fun fromAvro(record: Any): Result<Shopper, EventDecodeFailed> =
        when (record) {
            is AvroShopper -> Ok(
                Shopper.restore(
                    id = ShopperId(record.shopperId.toUuid()),
                    version = record.version,
                    cartId = CartId(record.cartId.toUuid()),
                    updatedAt = record.updatedAt.toInstant(),
                    signedIn = record.signedIn,
                    waiting = record.waiting.map { CartId(it.toUuid()) }
                )
            )
            else -> unknown(record)
        }
}
