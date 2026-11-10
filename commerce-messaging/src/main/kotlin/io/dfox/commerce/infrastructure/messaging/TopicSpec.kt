package io.dfox.commerce.infrastructure.messaging

/**
 * A topic's [name], such as "sales", and the [key] each of its events is kept in order by, such
 * as its aggregate's ID. Events with the same key stay in order, and others may not.
 */
class TopicSpec<E : Any>(val name: String, val key: (E) -> String)
