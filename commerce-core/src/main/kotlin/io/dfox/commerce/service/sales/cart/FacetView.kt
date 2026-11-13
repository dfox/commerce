package io.dfox.commerce.service.sales.cart

import io.dfox.commerce.domain.catalog.attribute.Attribute

/** An attribute a shopper can narrow the products by, with its values, most products first */
data class FacetView(val attribute: Attribute, val values: List<FacetValueView>)
