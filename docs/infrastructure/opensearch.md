# OpenSearch

[← README](../../README.md)

The [product search](../design/search.md) keeps its documents in a `SearchIndex`, a port in `commerce-search` that knows nothing about products and nothing about OpenSearch. `OpenSearchIndex`, in `commerce-opensearch`, is the index behind it. This document is about how it keeps the promises the port makes, and which parts of OpenSearch it leaves alone.

## Why a server

There can be several nodes, and each node's search subscription only handles the products in the partitions its group gives it. A search in each node's memory would only find those, so nodes have to share one index. OpenSearch is that index, and `OPENSEARCH_URL` says where it is.

`OpenSearchIndex` talks to OpenSearch's REST API with the JDK's `HttpClient`, rather than through a client library, so every request is plain to see in the code.

## Reading each language

OpenSearch reads text with analyzers. An analyzer splits text into words, then runs them through filters, each of which changes the words or drops some. `OpenSearchIndex` sets up its own analyzers when it makes the index. Every one splits words with OpenSearch's standard tokenizer, lowercases them and folds their accents away, so `Lámpara` and `LAMPARA` are the same word. A language's filters come in between: English and Spanish each have a stop filter with OpenSearch's list of their stop words, and a stemmer, `english` for English and `light_spanish` for Spanish, which only cuts off endings such as plurals. The stop words and stems are made before the accents go, since Spanish's list has "más" in it, not "mas".

The text and the body each have a field for English, one for Spanish, and one for every other language, which has no stop words or stemmer. A locale goes in its language's field, so `es-MX` text is read as Spanish. You can see what any of them makes of some text by asking OpenSearch's `_analyze` API with the analyzer's name, such as `es-body-stems`.

Stems and typing don't get along. A shopper who types `lampara` has typed all of "Lámpara", but the Spanish stemmer turns "Lámpara" into `lampar`, which `lampara` isn't the start of. So each field is kept twice. Its main field keeps the start of every word, from an `edge_ngram` filter, so "lamp" is kept as `l`, `la`, `lam` and `lamp`, and a word typed is compared with those whole. A `stems` field beside it keeps each word's stem, and the word typed is stemmed the same way. A word of a description keeps only starts of at least three letters, along with the whole word, which is how a short word such as `tv` only matches a whole word.

A search builds its query word by word, splitting what was typed at its spaces. Each word is a `match` query on every field, and only has to match one, so the words of a query can come from different names and languages. A word with no letter or digit is dropped before it's sent, since an analyzer makes nothing of it. A stop word leaves a `match` on a body's field with nothing to look for. There it's told to match everything, with `zero_terms_query`, so a stop word never stops a product being found by its description, and a separate clause asks that at least one word matches a description, so a query of only stop words finds nothing that way. A SKU is still a keyword field, compared whole by a prefix query, with a normalizer that lowercases it and folds its accents.

Ranks still use OpenSearch's scores, but only as constants. Each way of matching is a `constant_score` query that scores its rank, they're put together in a `dis_max`, which takes the best rather than adding them up, and the list is sorted by score, then by the order's key.

## Versions and refreshing

Each document is written by a short Painless script that OpenSearch runs on the document it has. It keeps the new one unless it's behind on any version the two share, and otherwise leaves what's there, which the bulk answer reports as a `noop`. So OpenSearch itself refuses a document behind what it has, and `putAll` says which it refused. OpenSearch's own external versions hold a single number, which can't say that one write is later on the product and earlier on the family. Two writes to one document at once are retried by OpenSearch, so the script always sees the other's. The versions are kept in the document but not indexed, since only the script reads them, and a family's version is named by its ID, which a mapping that refuses unknown fields couldn't list.

A write doesn't wait for OpenSearch to refresh the index, which it does every second, so a search sees it within a second. Waiting would let the subscription, which writes each change before it handles the next, manage only one change a second, so seeding the catalog would take minutes to show. A rebuild does wait, with `refresh()`, so the admin who asked for it sees every product once it's done, and so do the tests of the index.

## Grouped pages

A shopper's list has a [family](../design/search.md#listing-a-family-once) once, so a grouped search collapses each group's hits into one, by the document's `group` field.

A collapse only sees the hits of its own page, which matters for a page that starts after the first. Say a family's black lead matches "black lead" by its name, while its red one only mentions black in its description. The first page lists the family at rank 2. Pages later, among those of rank 1, the red lead matches again, and by then the page has nothing to collapse it into. So when a grouped page after the first finds a group by a description, `OpenSearchIndex` asks whether the group also has a match by name, and drops it if so, since an earlier page gave it. The page's place is written into the query too, rather than as a `search_after`, which can't be relied on together with a collapse.

## Counting facets

Each document's facets are nested documents, each a field and a value, so that a filter on Color only matches Color's values, and each facet's values can be counted on their own. The counts take one search with no hits. The facets that aren't filtered on are counted together, under a filter for everything picked, and each facet that is filtered on is counted on its own, under a filter for everything else.

A count is of listings, not products, so each value counts the distinct groups among its documents, with a `cardinality` aggregation under a `reverse_nested` one. OpenSearch counts distinct values closely rather than exactly once there are thousands of them.

## Knowing it's been built

The search is rebuilt when a node starts, and checked once a minute after that, unless the index says it has been built, as [Building it again](../design/search.md#building-it-again) explains. `OpenSearchIndex` keeps that mark in the index mapping's `_meta`, where no query sees it.

The index is made the first time a server uses it, and made again whenever it isn't there. Before each request, `OpenSearchIndex` asks with a `HEAD` whether the index is there, rather than remembering that it made it. OpenSearch makes an index for a write to one that isn't there, with a mapping it guesses, where the sort keys are text that can't be sorted on, so every listing would fail. Asking first means an index that OpenSearch loses while the nodes run comes back with its own mapping and no mark, and the next check builds it again. Only an answer that there's no such index counts as missing, so an OpenSearch that's too busy to answer fails the request with what it said. Only making the index takes a lock, so a node's searches don't wait for each other's check, and every request waits for a node's first use, since a search that found the index while it was being made could reach a shard that isn't ready yet. A search that comes while an index that OpenSearch lost is being made again can still do that, and fails, which is the price of not making every search wait in line.

OpenSearch in `compose.yaml` has no volume, since the index holds nothing the products topic doesn't. If its container is removed, the index is built again from the topic within a minute. `./reset.sh` deletes the index along with the topics, since a rebuild only writes, and an index kept across a reset would still find the products from before it. It deletes every index whose name starts `commerce-products`, so one left from before a change of shape goes too.

An index changes shape as the search learns new things. A new field can be added to an index that's there, since the mapping is added to the first time each server uses it, and its documents have nothing in the field until they're written again, by a change or by a rebuild. A new order is one such field, and a document with no key for the order it's listed in would break paging, so adding one also takes away the mark that says the index is built, and the next check builds it again. A field's type or analyzer can't change, though, and nor can the analyzers themselves. So the index's name, `commerce-products-3` unless `OpenSearchConfig` says otherwise, has a number that goes up with each such change. The next start finds no index by the new name, makes it, and builds it from the topic. The old one is left until a reset.

## The index of records

The [index of records](../design/processes.md#finding-what-a-request-did) is a second index, `commerce-records-1` unless `OpenSearchConfig` says otherwise, behind a port of its own, `RecordIndex`, kept by [`OpenSearchRecordIndex`](../../commerce-opensearch/src/main/kotlin/io/dfox/commerce/infrastructure/search/opensearch/OpenSearchRecordIndex.kt). It reads no language, so it has no analyzers: every field is a keyword, compared whole, apart from the record's details, which are kept but never searched, and its time, which is a date to the millisecond, as Kafka keeps it. A record is written under its topic and its place there, with no version, since a record never changes, so writing it again only writes the same thing.

A page is a `term` query on the correlation ID or the actor, sorted by time and then by ID, which breaks a tie between records a command wrote together. The next page starts after the last one's place with a `search_after`, which is safe here, since nothing is collapsed. It asks for one more record than the page holds, which says whether there's another page. Writes don't wait for a refresh, as the product search's don't, and the indexer gathers records for a second between writes, so a record can be found within about two seconds. It's marked built the same way, in its mapping's `_meta`, and `./reset.sh` deletes it with the product search's. It's made, and made again, as the product search's is, so an index that OpenSearch loses while the nodes run comes back with its own mapping and no mark, and the next check builds it again.

Both indexes send their requests through `OpenSearchHttp`, which says whether an index is there, makes one, reads and writes its mark, and says what OpenSearch answered when it refuses something.

## Tests

`SearchIndexContract`, in `commerce-search`'s test fixtures, holds an index to the rules a shopper relies on: what matches, the order, grouping, paging and the counts. `OpenSearchIndexTest` runs it on OpenSearch in a container, from `OpenSearchTestServer` in `commerce-opensearch`'s test fixtures. `RecordIndexContract` does the same for an index of records: each lookup's order, ties, paging, and that writing a record again changes nothing. `OpenSearchRecordIndexTest` runs it. Every other module's tests mock the port.
