# Module commerce-infrastructure

What runs around the repositories: the periodic jobs, `IndexedProductSearch`, which keeps products in a search index, and `IndexedRecords`, which keeps every topic's records in an index of their own. It sees only the ports for the log and the indexes, and its tests mock them.

# Package io.dfox.commerce.infrastructure

`PeriodicJob`, which runs background work on a timer.

# Package io.dfox.commerce.infrastructure.catalog.search

The product search, which keeps products in a `SearchIndex`, up to date from the products and families topics.

# Package io.dfox.commerce.infrastructure.backoffice

The back office's index of every record, which keeps each topic's records in a `RecordIndex`, found by the work they were written for.
