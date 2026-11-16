package io.dfox.commerce.service.backoffice

/**
 * A place in a product's history, which is newest first: the page after it starts with the
 * version before [version]
 */
data class ProductHistoryCursor(val version: Int)
