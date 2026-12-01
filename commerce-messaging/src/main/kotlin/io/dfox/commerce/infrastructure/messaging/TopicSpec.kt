package io.dfox.commerce.infrastructure.messaging

/**
 * A topic's name and how its events are keyed. Events with the same key stay in order, and others
 * may not.
 *
 * @property name the topic's name, such as "sales"
 * @property key the key an event is kept in order by, such as its aggregate's ID
 */
class TopicSpec<E : Any>(val name: String, val key: (E) -> String)
