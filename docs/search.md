# Product search

[← README](../README.md)

A shopper who wants a lamp shouldn't have to page through every product to find one, and neither should an admin who wants to change its price. So both product lists can be searched, by the start of a SKU, by the start of the words in a name, or by the words in a description, in any language. The lists are in order of the products' names, in the reader's language, whether anything has been typed or not, except that products found by a description come after the rest.

A shopper can also narrow the list by the products' [attributes](domain.md#attributes), such as only the blue ones, with a count beside each value.

None of that is something the catalog's repository is good at. It keeps each product by its ID and indexes it by SKU, which is what saving and finding one product needs. A list ordered by name, in each language, is a different shape of data, and so is a count of every blue product. So the search is a read model of its own, kept up to date from the products topic, the same way the sales are kept up from sales' log. This document goes through how it's kept up, how it matches and orders products, how it narrows and counts them, where it's kept and how it's built again.

## A read model kept up from the products topic

`IndexedProductSearch`, in `infrastructure.catalog.search`, has a subscription to the products topic called `product-search`. When a product is created or changed, the subscription loads the product from `ProductRepository` and writes it to the index as it is now, with its version. The event is only a note that the product changed. That keeps the handler simple, since it never has to work out a product's state from a `ProductUpdated`, which doesn't carry the SKU.

The version is what makes this safe. The index refuses to write a version older than the one it has, so it doesn't matter if an event is delivered twice, or a rebuild runs while the subscription is catching up, or two nodes both handle a partition for a moment while it moves between them. The worst any of those can do is write the same version again.

Now and then a node's copy of the products is a moment behind the products topic, since each node reads its copy as Kafka Streams writes it. If the node's copy doesn't have the event yet when the subscription handles it, the handler returns `ProductCopyBehind`, reports it, and the event is tried again a moment later.

The services use the search through the `ProductSearch` port in `service.catalog.search`. It only finds IDs. `CartService` and `AdminService` then load the products themselves with `findByIds`, so what's shown is always the product as the catalog has it now, even when the search hasn't caught up. Say an admin renames a lamp to "Floor lamp". For a moment, a search for "desk" can still find it, but the list shows its new name.

## Matching and order

How text is matched is decided in one place, `SearchText` in `commerce-search`. It lowercases the text, removes accents and splits it into words wherever there's something other than a letter or a digit. A product matches a query if the whole query is the start of its SKU, or if every word of the query is the start of a word in one of its names. So `lampara de` finds "Lámpara de escritorio", `LAMP-0` finds `LAMP-001`, and a blank query finds every product.

Descriptions are matched too, but more carefully, because they're long. Say a shopper types `de` on the way to `desk`. Matched the way names are, it would find every product with a Spanish description, since nearly all of them have a "de" somewhere. So `SearchText` leaves stop words out of a description, the words in English and Spanish that say nothing about what it describes, such as "the", "for", "de" and "con". And a word of the query only matches the start of a description's word if it's at least three letters long. A shorter one has to be the whole word, so `tv` finds "fits a tv" but `tw` doesn't find "two". A product matches by its description if the query has words other than stop words, and each of those either starts a word of a name or matches a word of a description. So `linen lamp` finds a "Desk lamp" whose description mentions linen, though neither its name nor its description has both words.

A shopper who types `lamp` wants lamps first, not a shade whose description says it fits any lamp. So a product's rank says how it matched. A match by SKU or name ranks 2, a match that needed a description ranks 1, and a blank query ranks every product 2. The list has every product of rank 2 first, then those of rank 1, each in order of their names. We didn't use a score of how relevant each product is, as a search engine would. Two ranks can be stated exactly, so `SearchIndexContract` can check the order exactly, and a page can still start at a place, which a score that shifts as products change wouldn't allow.

The order is by name, but a name depends on the language. "Apple" comes before "Banana" in English, but in Spanish the same two products are "Manzana" and "Plátano", and a product with no Spanish name sorts by its English one. So the index keeps an order for each language the shop is written in. `SortLanguage` lists those, English and Spanish, and its `nameIn` picks the name a reader in that language sees, falling back to English as product text does. Each product gets a sort key for each language: its name in that language, run through `SearchText`, then a `\u0001`, then its SKU. The SKU keeps products with the same name in a fixed order, and `\u0001` comes before any character a name can have, so "Lamp" sorts before "Lamp shade".

The route turns `Accept-Language` into a `SortLanguage` and passes it to the service, which hands it to the search. That's the one place a service sees the request's language. It only picks an order, and the service never reads text in it, so product text is still picked by the mapping in `api`, as everywhere else.

A page starts after the last product's place in the order, its rank, sort key and ID, which `ProductCursor` holds. A page that ends among the products of rank 2 carries on with the rest of them, and then starts again at the top of the order for those of rank 1. [Long lists come in pages](http-api.md#long-lists-come-in-pages) explains why a place is better than a count.

## Listing a family once

A dog lead in four colours is four products, in a [product family](domain.md#product-families), but a shopper's list should have it once. The admin's list still has every product, since each has its own price and stock to change. So the port has two searches: `search` finds products, and `searchListings` finds listings, where a listing is a family, or a product that's in none.

Each product is still a document of its own in the index, with a group, which is its family's ID, or its own if it's in none. A grouped search gives one document from each group, so a page holds a page's worth of listings, and the server still does the paging. A family is found when one of its products matches both what was typed and everything picked, so a hoodie that comes in black cotton and red leather isn't found by Black and Leather together. Its products are also found by the family's own name and description.

Listings are in order of the family's name rather than its products', so every product in a family has the same sort key in that order, the family's name and then its ID. The index keeps both orders for each language. A `ListingCursor` is a place among listings, whose ID is the family's or the product's.

A page that starts after a place needs some care. Say a shopper searches for "black lead", and a family's black lead matches by its name while its red one only mentions black in its description. The first page lists the family at rank 2. Pages later, among those of rank 1, the red lead matches again, and by then the page has nothing to collapse it into. So when a grouped page after the first finds a group by a description, `OpenSearchIndex` asks whether the group also has a match by name, and drops it if so, since an earlier page gave it. The page's place is written into the query too, rather than as a `search_after`, which can't be relied on together with a collapse.

The search only says which listings match. `CartService.findListings` loads the families and their products, and makes a `ListingView` of each: the products that are in it, the lowest price, how many are available of them all, how many values they have for each attribute, and the product that shows for it. That's the family's first, or the first that matches what's picked, so picking Red shows the red lead.

A product's document now depends on its family too, so a second subscription, `product-search-families`, reads the families' topic and writes a family's products again when it changes. A document's version is the product's version and its family's added together, since neither ever goes down. If a product and its family change at the same moment, on nodes whose copies are each a moment behind on the other, two different documents can have the same version, and the one written last stays. [#98 in the plan](../PLAN.md#98-a-product-and-its-family-changing-at-once-can-leave-an-old-document-in-the-search) describes it.

## Narrowing by attributes

Each attribute a product has values for is a facet of its document, named by the attribute's ID, with the product's values. Renaming an attribute doesn't touch the index, since nothing in it is the name. The shop's list takes a `ProductFilter`, the values a shopper picked for each attribute. A product matches if, for each attribute, it has one of the values picked for it. So picking Blue and Red under Color finds either, and picking Cotton under Material as well finds only those that are also cotton. Values are compared exactly, as they're kept.

A count is of listings, not products, so it matches the number of cards that picking the value gives. A family counts once for each value that one of its products has. OpenSearch counts distinct groups, which it does closely rather than exactly once there are thousands.

The counts are the more interesting part. Say a shopper has picked Blue. If Red counted only the products that match what's picked, it would say 0, since none of them are red, and the shopper couldn't tell that picking Red as well would add six more. So each attribute's counts are narrowed by what's picked for every other attribute, but not by what's picked for that one. With Blue picked, Red says how many red listings there are, and Material counts only the blue ones. That's what most shops do *(inferred)*, and it's what `SearchIndex.countFacets` promises.

The counts are a separate request from the list. A list comes in pages, and counting again for each page would do the same work every time. `ProductSearch.countValues` gives each attribute's values, those most listings have first, and `CartService.findFacets` names the attributes and adds any value that's picked but that no product has, with a count of 0, so a shopper can still unpick it. Each attribute lists at most 20 values, which [#46](../PLAN.md#46-a-facet-lists-only-its-20-most-common-values) describes. An attribute in a filter that doesn't exist, which only a made-up URL could name, is left out.

OpenSearch counts them in one search with no hits. Each document's facets are nested documents, each a field and a value, so that a filter on Color only matches Color's values, and each facet's values can be counted on their own. The facets that aren't filtered on are counted together, under a filter for everything picked. Each facet that is filtered on is counted on its own, under a filter for everything else. `SearchIndexContract` holds the counts and their order to what a shopper should see.

## The index and its contract

The search keeps products in a `SearchIndex`, a port in `commerce-search` that knows nothing about products. A `SearchDocument` has an ID, a version, keywords that are matched whole, such as a SKU, text that's matched word by word, such as names, a body that ranks below them, such as descriptions, a sort key for each order, and a group. `SearchIndexContract` holds an index to the rules a shopper relies on, and `OpenSearchIndexTest` runs it.

`OpenSearchIndex`, in `commerce-opensearch`, keeps them in OpenSearch, which `OPENSEARCH_URL` locates. It talks to OpenSearch's REST API with the JDK's `HttpClient`, so every request is plain to see in the code. OpenSearch would normally analyse text itself, with its own idea of words, and probably stemming too. We don't let it. Each document is written with the words `SearchText` made, as keyword fields that OpenSearch compares exactly, and a search is a prefix query on them. That gives up stemming and scoring by relevance, and in return which products a search finds is decided by `SearchText`, in our own code, where you can see it. Ranks still use OpenSearch's scores, but only as constants. Each way of matching is a `constant_score` query that scores its rank, they're put together in a `dis_max`, which takes the best rather than adding them up, and the list is sorted by score, then by the order's key. Each document is written with its version as `external_gte`, so OpenSearch itself refuses an older one. A write doesn't wait for OpenSearch to refresh the index, which it does every second, so a search sees it within a second. Waiting would let the subscription, which writes each change before it handles the next, manage only one change a second, so seeding the catalog would take minutes to show. A rebuild does wait, with `refresh()`, so the admin who asked for it sees every product once it's done, and so do the tests of the index.

There can be several nodes, and each node's subscription only handles the products in the partitions its group gives it. A search in each node's memory would only find those, so nodes have to share one index. That's why the search is in OpenSearch, which every node shares.

## Building it again

The search holds nothing that the products topic doesn't, so it can be thrown away and built again. `rebuild` reads the topic, but only acts on each product's `ProductCreated`, since a product's later events change the same product. It loads the products a hundred at a time and writes them as they are now. Products are never deleted, so a rebuild never has anything to remove: it writes every product over what the index has, and that's it.

When a node starts, the node that runs the sweeps calls `buildIfNew`, which rebuilds the search unless the index says it has been built. A rebuild marks the index when it finishes, and `OpenSearchIndex` keeps the mark in the index's mapping, where no query sees it. It goes by the mark rather than whether the index is empty, because of what the other nodes do meanwhile. Say OpenSearch has restarted with an empty index, and a node that doesn't sweep starts its subscriptions at once. Its search subscription carries on from where the group got to, so it puts in only the products changed since. If that happened before the sweeper looked, an index that was merely not empty would never be built, and it would only find those few. So OpenSearch in `compose.yaml` has no volume. If its container is removed, the next start builds the index again from the topic. The admin page has a "Rebuild search" button too, `POST /admin/search/rebuild`, which reports `SearchRebuilt` with how many products it wrote.

There's one thing a rebuild can't put right. Since it only writes, an index that outlives its topics, such as one kept while Kafka was reset, still finds the products from before. The services leave out any product the catalog doesn't have, so nothing breaks, but pages come back with gaps. That's why `reset.sh` deletes the index along with the topics.

## What it costs

The search lags the catalog. An admin who creates a product can reload the list and not see it for a moment, and a shopper sees a new product a moment after it's saved. On OpenSearch that moment includes up to a second for the index to refresh. The tests that list products straight after saving them have to wait for the subscription, as `CaughtUpProductSearch` and `ServerTest`'s index do.

An index built before documents had groups has another mark for being built, so the next start builds it again. An index made before attributes or descriptions were searched gets the new field the next time it's used, since the mapping is added to each time. Its documents have no facets, or can't be found by their descriptions, until they're written again, by a change or by a rebuild.

Without stemming, a description only matches the words it has. `lamp` finds "lamps", since it's the start of it, but `lamps` doesn't find "lamp", and Spanish plurals such as "lámparas" have the same trouble. The stop words are a fixed list for English and Spanish, so a third language would need its own.

A product with a name only in a regional language, such as `es-MX`, has no plain Spanish name, so it sorts by its English name in the Spanish list. A reader asking for `es-MX` still sees its `es-MX` name, so in that list it can look out of place. It's rare enough that we leave it.

[HTTP API](http-api.md#finding-products) has the `q` parameter and its errors, and [Frontend](frontend.md) has the search box.
