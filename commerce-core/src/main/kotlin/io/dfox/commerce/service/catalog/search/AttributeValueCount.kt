package io.dfox.commerce.service.catalog.search

import io.dfox.commerce.domain.catalog.attribute.AttributeValue

/**
 * How many listings have a product with a value for an attribute.
 *
 * @property value the value
 * @property count how many listings
 */
data class AttributeValueCount(val value: AttributeValue, val count: Int)
