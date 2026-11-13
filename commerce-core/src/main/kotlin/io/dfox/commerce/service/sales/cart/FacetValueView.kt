package io.dfox.commerce.service.sales.cart

import io.dfox.commerce.domain.catalog.attribute.AttributeValue

/**
 * One value of an attribute, with how many products have it, counting what's picked for the other
 * attributes but not for this one, and whether the shopper has [picked] it
 */
data class FacetValueView(val value: AttributeValue, val count: Int, val picked: Boolean)
