package io.dfox.commerce.service.catalog.search

import io.dfox.commerce.domain.catalog.attribute.AttributeValue

/** How many listings have a product with [value] for an attribute */
data class AttributeValueCount(val value: AttributeValue, val count: Int)
