package io.dfox.commerce.infrastructure.search.opensearch

import io.dfox.commerce.infrastructure.search.RecordIndex
import io.dfox.commerce.infrastructure.search.RecordIndexContract
import kotlin.test.AfterTest

/** The index of records on a real OpenSearch, held to the contract every record index must keep */
class OpenSearchRecordIndexTest : RecordIndexContract() {

    private val indexes = mutableListOf<OpenSearchRecordIndex>()

    // Each test has an index of its own, so tests never see each other's records
    override fun index(): RecordIndex = OpenSearchTestServer.recordIndex().also { indexes += it }

    @AfterTest
    fun closeIndexes() = indexes.forEach { it.close() }
}
