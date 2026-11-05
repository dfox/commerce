package io.dfox.commerce.domain

import kotlin.uuid.Uuid

interface ProductRepository {
    fun findById(id: Uuid): Product?
}