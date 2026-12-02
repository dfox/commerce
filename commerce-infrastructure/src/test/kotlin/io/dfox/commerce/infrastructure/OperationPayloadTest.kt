package io.dfox.commerce.infrastructure

import io.dfox.commerce.domain.catalog.family.ProductFamilyId
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.infrastructure.catalog.search.ProductCopyBehind
import io.dfox.commerce.infrastructure.catalog.search.ProductFamilyCopyBehind
import io.dfox.commerce.infrastructure.messaging.JsonMessages
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

/** What the search and the periodic jobs report, as the operations topic holds it */
class OperationPayloadTest {

    private fun payloadOf(report: Any) = JsonMessages.operation(report, source = "test").payload

    @Test
    fun `a copy that's behind is written with what it hasn't read yet`() {
        val productId = ProductId.random()
        val familyId = ProductFamilyId.random()

        assertEquals("""{"productId":"$productId","sequenceNumber":3}""", payloadOf(ProductCopyBehind(productId, sequenceNumber = 3)))
        assertEquals("""{"familyId":"$familyId"}""", payloadOf(ProductFamilyCopyBehind(familyId)))
    }

    @Test
    fun `a job that failed is written with when, which job and why`() {
        val failed = PeriodicJobFailed(Instant.parse("2026-01-01T12:00:00Z"), "cart-expiry", IllegalStateException("Store unreachable"))

        assertEquals(
            """{"createdAt":"2026-01-01T12:00:00Z","job":"cart-expiry","cause":"java.lang.IllegalStateException: Store unreachable"}""",
            payloadOf(failed)
        )
    }
}
