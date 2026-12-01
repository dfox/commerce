package io.dfox.commerce.service.sales.cart

import io.dfox.commerce.domain.catalog.attribute.Attribute

/**
 * An attribute a shopper can narrow the products by.
 *
 * @property attribute the attribute, such as Color
 * @property values its values, those most listings have first
 */
data class FacetView(val attribute: Attribute, val values: List<FacetValueView>)
