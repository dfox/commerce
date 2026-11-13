package io.dfox.commerce.domain.catalog.attribute

import kotlin.time.Instant

/**
 * An attribute's place in the list of attributes, oldest first. Two can be created at the same
 * moment, so the ID breaks the tie.
 */
data class AttributeCursor(val createdAt: Instant, val attributeId: AttributeId) : Comparable<AttributeCursor> {

    override fun compareTo(other: AttributeCursor): Int = OLDEST_FIRST.compare(this, other)

    companion object {
        private val OLDEST_FIRST = compareBy<AttributeCursor> { it.createdAt }.thenBy { it.attributeId.value }

        fun of(attribute: Attribute): AttributeCursor = AttributeCursor(attribute.createdAt, attribute.id)
    }
}
