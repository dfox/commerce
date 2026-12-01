# Module commerce-infrastructure

What runs around the repositories: the periodic jobs, and `IndexedProductSearch`, which keeps products in a search index. It sees only the ports for the log and the index, and its tests mock them.

# Package io.dfox.commerce.infrastructure

`PeriodicJob`, which runs background work on a timer.

# Package io.dfox.commerce.infrastructure.catalog.search

The product search, which keeps products in a `SearchIndex`, up to date from the products and families topics.
