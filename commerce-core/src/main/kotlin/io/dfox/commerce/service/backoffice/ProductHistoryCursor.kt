package io.dfox.commerce.service.backoffice

/**
 * A place in a product's history, which is newest first.
 *
 * @property version the version the page after it starts before
 */
data class ProductHistoryCursor(val version: Int)
