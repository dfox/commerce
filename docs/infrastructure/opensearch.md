# OpenSearch

[← README](../../README.md)

The [product search](../design/search.md) keeps its documents in a `SearchIndex`, a port in `commerce-search` that knows nothing about products and nothing about OpenSearch. `OpenSearchIndex`, in `commerce-opensearch`, is the index behind it. This document is about how it keeps the promises the port makes, and which parts of OpenSearch it leaves alone.

## Why a server

There can be several nodes, and each node's search subscription only handles the products in the partitions its group gives it. A search in each node's memory would only find those, so nodes have to share one index. OpenSearch is that index, and `OPENSEARCH_URL` says where it is.

`OpenSearchIndex` talks to OpenSearch's REST API with the JDK's `HttpClient`, rather than through a client library, so every request is plain to see in the code.

## Matching without OpenSearch's analysis

OpenSearch would normally analyse text itself, with its own idea of words, and probably stemming too. We don't let it. Each document is written with the words `SearchText` made, as keyword fields that OpenSearch compares exactly, and a search is a prefix query on them. That gives up stemming and scoring by relevance, and in return which products a search finds is decided by `SearchText`, in our own code, where you can see it.

Ranks still use OpenSearch's scores, but only as constants. Each way of matching is a `constant_score` query that scores its rank, they're put together in a `dis_max`, which takes the best rather than adding them up, and the list is sorted by score, then by the order's key.

## Versions and refreshing

Each document is written with its version as `external_gte`, so OpenSearch itself refuses one older than it has. That's how the index keeps the port's promise that a late or repeated write can't put an older product back.

A write doesn't wait for OpenSearch to refresh the index, which it does every second, so a search sees it within a second. Waiting would let the subscription, which writes each change before it handles the next, manage only one change a second, so seeding the catalog would take minutes to show. A rebuild does wait, with `refresh()`, so the admin who asked for it sees every product once it's done, and so do the tests of the index.

## Grouped pages

A shopper's list has a [family](../design/search.md#listing-a-family-once) once, so a grouped search collapses each group's hits into one, by the document's `group` field.

A collapse only sees the hits of its own page, which matters for a page that starts after the first. Say a family's black lead matches "black lead" by its name, while its red one only mentions black in its description. The first page lists the family at rank 2. Pages later, among those of rank 1, the red lead matches again, and by then the page has nothing to collapse it into. So when a grouped page after the first finds a group by a description, `OpenSearchIndex` asks whether the group also has a match by name, and drops it if so, since an earlier page gave it. The page's place is written into the query too, rather than as a `search_after`, which can't be relied on together with a collapse.

## Counting facets

Each document's facets are nested documents, each a field and a value, so that a filter on Color only matches Color's values, and each facet's values can be counted on their own. The counts take one search with no hits. The facets that aren't filtered on are counted together, under a filter for everything picked, and each facet that is filtered on is counted on its own, under a filter for everything else.

A count is of listings, not products, so each value counts the distinct groups among its documents, with a `cardinality` aggregation under a `reverse_nested` one. OpenSearch counts distinct values closely rather than exactly once there are thousands of them.

## Knowing it's been built

The search is rebuilt when a node starts, unless the index says it has been built, as [Building it again](../design/search.md#building-it-again) explains. `OpenSearchIndex` keeps that mark in the index mapping's `_meta`, where no query sees it.

OpenSearch in `compose.yaml` has no volume, since the index holds nothing the products topic doesn't. If its container is removed, the next start builds the index again from the topic. `./reset.sh` deletes the index along with the topics, since a rebuild only writes, and an index kept across a reset would still find the products from before it.

An index changes shape as the search learns new things. An index built before documents had groups has another mark for being built, so the next start builds it again. An index made before attributes or descriptions were searched gets the new field the next time it's used, since the mapping is added to each time. Its documents have no facets, or can't be found by their descriptions, until they're written again, by a change or by a rebuild.

## Tests

`SearchIndexContract`, in `commerce-search`'s test fixtures, holds an index to the rules a shopper relies on: what matches, the order, grouping, paging and the counts. `OpenSearchIndexTest` runs it on OpenSearch in a container, from `OpenSearchTestServer` in `commerce-opensearch`'s test fixtures. Every other module's tests mock the port.
