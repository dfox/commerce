package io.dfox.commerce.infrastructure.store.redis

import io.dfox.commerce.infrastructure.store.ValueSpec

/** How the values of [spec] are written as bytes in Redis, and read back */
class StoreCodec<V : Any>(
    val spec: ValueSpec<V>,
    val encode: (V) -> ByteArray,
    val decode: (ByteArray) -> V
)
