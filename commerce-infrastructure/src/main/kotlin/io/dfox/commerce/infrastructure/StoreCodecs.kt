package io.dfox.commerce.infrastructure

import io.dfox.commerce.infrastructure.cluster.StreamOwners
import io.dfox.commerce.infrastructure.store.StoreCodec
import io.dfox.commerce.infrastructure.store.ValueSpec

/**
 * How every kind of value kept in the store is written, in a store that keeps bytes, such as
 * Redis, which is only the stream owners now, as plain text
 */
object StoreCodecs {

    val all: List<StoreCodec<*>> = listOf(
        text(StreamOwners.OWNERS)
    )

    private fun text(spec: ValueSpec<String>) = StoreCodec(spec, encode = String::toByteArray) { String(it) }
}
