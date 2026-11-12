package io.dfox.commerce.infrastructure.store

/** How the values of [spec] are written as bytes in a store that keeps bytes, such as Redis, and read back */
class StoreCodec<V : Any>(
    val spec: ValueSpec<V>,
    val encode: (V) -> ByteArray,
    val decode: (ByteArray) -> V
)
