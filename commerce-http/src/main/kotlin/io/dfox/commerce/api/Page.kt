package io.dfox.commerce.api

import com.github.michaelbull.result.getOr
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.operations.deadletter.DeadLetterCursor
import io.dfox.commerce.domain.operations.deadletter.DeadLetterId
import io.dfox.commerce.domain.sales.order.OrderCursor
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.service.backoffice.EntityHistoryCursor
import io.dfox.commerce.service.backoffice.ProductHistoryCursor
import io.dfox.commerce.service.catalog.search.ListingCursor
import io.dfox.commerce.service.catalog.search.ProductCursor
import io.dfox.commerce.service.reporting.ProductSalesCursor
import io.dfox.commerce.validation.uuid
import java.util.Base64
import kotlin.time.Instant
import kotlin.uuid.Uuid
import io.dfox.commerce.domain.Page as DomainPage

/**
 * Part of a long list.
 *
 * @property items the page's items
 * @property next what's sent back as `after` to get the following page, or null on the last one. It's
 * opaque: the client passes it on as it is, and never reads or builds one.
 */
data class Page<T>(val items: List<T>, val next: String?)

/**
 * Maps a page for clients.
 *
 * @param cursor writes the place the next page starts after
 * @param item maps each item
 * @return its [Page]
 */
fun <T, C, R> DomainPage<T, C>.toApi(cursor: (C) -> String, item: (T) -> R): Page<R> =
    Page(items.map(item), next?.let(cursor))

/**
 * Writes a cursor. Base64 keeps it opaque, so that a client doesn't come to rely on what's inside it.
 *
 * @param text what it holds
 * @return the cursor
 */
internal fun encode(text: String): String = Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray())

/**
 * Reads a cursor that [encode] wrote.
 *
 * @param cursor the cursor
 * @return what it holds, or null if it isn't Base64
 */
internal fun decode(cursor: String): String? =
    try {
        String(Base64.getUrlDecoder().decode(cursor))
    } catch (_: IllegalArgumentException) {
        null
    }

/**
 * Writes a listing's place in the shop's list for clients.
 *
 * @return the cursor, which [listingCursor] reads back
 */
fun ListingCursor.toApi(): String = encode("$rank $key $listingId")

/**
 * Reads a listing's place, as [productCursor] reads one.
 *
 * @param cursor the cursor, as the client sent it
 * @return the place, or null if it can't be read
 */
fun listingCursor(cursor: String): ListingCursor? =
    placeIn(cursor)?.let { (rank, key, id) ->
        uuid(id).getOr(null)?.let { listingId -> ListingCursor(rank, key, listingId) }
    }

/**
 * Writes a product's place in a list for clients.
 *
 * @return the cursor, which [productCursor] reads back
 */
fun ProductCursor.toApi(): String = encode("$rank $key $productId")

/**
 * Reads a product's place.
 *
 * @param cursor the cursor, as the client sent it
 * @return the place, or null if it can't be read
 */
fun productCursor(cursor: String): ProductCursor? =
    placeIn(cursor)?.let { (rank, key, id) ->
        ProductId.of(id).getOr(null)?.let { productId -> ProductCursor(rank, key, productId) }
    }

/**
 * The rank, key and ID in [cursor], or null if it can't be read. The key can hold spaces, but the
 * rank and ID can't, so the rank is whatever comes before the first one, and the ID whatever
 * follows the last.
 */
private fun placeIn(cursor: String): Triple<Int, String, String>? =
    decode(cursor)?.let { text ->
        val first = text.indexOf(' ')
        val last = text.lastIndexOf(' ')
        if (first < 0 || first == last) {
            null
        }
        else {
            text.substring(0, first).toIntOrNull()?.let { rank ->
                Triple(rank, text.substring(first + 1, last), text.substring(last + 1))
            }
        }
    }

/**
 * Writes an order's place in a list for clients.
 *
 * @return the cursor, which [orderCursor] reads back
 */
fun OrderCursor.toApi(): String = encode("$placedAt $orderId")

/**
 * Reads a order's place.
 *
 * @param cursor the cursor, as the client sent it
 * @return the place, or null if it can't be read
 */
fun orderCursor(cursor: String): OrderCursor? =
    decode(cursor)?.split(" ")?.takeIf { it.size == 2 }?.let { (placedAt, orderId) ->
        try {
            OrderCursor(Instant.parse(placedAt), OrderId(Uuid.parse(orderId)))
        } catch (_: IllegalArgumentException) {
            null
        }
    }

/**
 * Writes a dead letter's place in a list for clients.
 *
 * @return the cursor, which [deadLetterCursor] reads back
 */
fun DeadLetterCursor.toApi(): String = encode("$deadLetteredAt $deadLetterId")

/**
 * Reads a dead letter's place.
 *
 * @param cursor the cursor, as the client sent it
 * @return the place, or null if it can't be read
 */
fun deadLetterCursor(cursor: String): DeadLetterCursor? =
    decode(cursor)?.split(" ")?.takeIf { it.size == 2 }?.let { (deadLetteredAt, deadLetterId) ->
        try {
            DeadLetterCursor(Instant.parse(deadLetteredAt), DeadLetterId(Uuid.parse(deadLetterId)))
        } catch (_: IllegalArgumentException) {
            null
        }
    }

/**
 * Writes a product's place among the sales for clients.
 *
 * @return the cursor, which [productSalesCursor] reads back
 */
fun ProductSalesCursor.toApi(): String = encode("$unitsSold $productId")

/**
 * Reads a product's place among the sales.
 *
 * @param cursor the cursor, as the client sent it
 * @return the place, or null if it can't be read
 */
fun productSalesCursor(cursor: String): ProductSalesCursor? =
    decode(cursor)?.split(" ")?.takeIf { it.size == 2 }?.let { (unitsSold, productId) ->
        unitsSold.toIntOrNull()?.let { units ->
            ProductId.of(productId).getOr(null)?.let { id -> ProductSalesCursor(units, id) }
        }
    }

/**
 * Writes a place in a product's history for clients.
 *
 * @return the cursor, which [productHistoryCursor] reads back
 */
fun ProductHistoryCursor.toApi(): String = encode("$version")

/**
 * Reads a place in a product's history.
 *
 * @param cursor the cursor, as the client sent it
 * @return the place, or null if it can't be read
 */
fun productHistoryCursor(cursor: String): ProductHistoryCursor? =
    decode(cursor)?.toIntOrNull()?.let(::ProductHistoryCursor)

/**
 * Writes a place in an entity's log for clients.
 *
 * @return the cursor, which [entityHistoryCursor] reads back
 */
fun EntityHistoryCursor.toApi(): String = encode("$sequenceNumber")

/**
 * Reads a place in an entity's log.
 *
 * @param cursor the cursor, as the client sent it
 * @return the place, or null if it can't be read
 */
fun entityHistoryCursor(cursor: String): EntityHistoryCursor? =
    decode(cursor)?.toIntOrNull()?.let(::EntityHistoryCursor)
