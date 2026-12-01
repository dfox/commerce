package io.dfox.commerce.service.sales.cart

import io.dfox.commerce.domain.catalog.attribute.AttributeValue

/**
 * One value of an attribute a shopper can narrow the products by.
 *
 * @property value the value, such as Blue
 * @property count how many listings have it, counting what's picked for the other attributes but not
 * for this one, so it's how many picking it would add
 * @property picked whether the shopper has picked it
 */
data class FacetValueView(val value: AttributeValue, val count: Int, val picked: Boolean)
