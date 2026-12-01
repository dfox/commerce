package io.dfox.commerce.domain.catalog.attribute

import kotlin.time.Instant

/**
 * An attribute's place in the list of attributes, oldest first, which a page of attributes starts
 * after. Two can be created at the same moment, so the ID breaks the tie.
 *
 * @property createdAt when the attribute was made
 * @property attributeId the attribute
 */
data class AttributeCursor(val createdAt: Instant, val attributeId: AttributeId) : Comparable<AttributeCursor> {

    /**
     * Compares two places, so that the older attribute comes first.
     *
     * @param other the other place
     * @return less than zero if this comes first, more than zero if [other] does, or zero for the
     * same place
     */
    override fun compareTo(other: AttributeCursor): Int = OLDEST_FIRST.compare(this, other)

    /** Makes a cursor from an attribute */
    companion object {
        private val OLDEST_FIRST = compareBy<AttributeCursor> { it.createdAt }.thenBy { it.attributeId.value }

        /**
         * Finds an attribute's place in the list.
         *
         * @param attribute the attribute
         * @return its place
         */
        fun of(attribute: Attribute): AttributeCursor = AttributeCursor(attribute.createdAt, attribute.id)
    }
}
