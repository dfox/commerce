package io.dfox.commerce.infrastructure.search

class InMemorySearchIndexTest : SearchIndexContract() {
    override fun index(sorts: Set<String>): SearchIndex = InMemorySearchIndex(sorts)
}
