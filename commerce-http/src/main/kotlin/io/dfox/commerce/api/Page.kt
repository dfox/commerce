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
 * Part of a long list. [next] is sent back as `after` to get the following page, and is null on
 * the last one. It's opaque: the client passes it on as it is, and never reads or builds one.
 */
data class Page<T>(val items: List<T>, val next: String?)

fun <T, C, R> DomainPage<T, C>.toApi(cursor: (C) -> String, item: (T) -> R): Page<R> =
    Page(items.map(item), next?.let(cursor))

// Base64 keeps a cursor opaque, so that a client doesn't come to rely on what's inside it
internal fun encode(text: String): String = Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray())

internal fun decode(cursor: String): String? =
    try {
        String(Base64.getUrlDecoder().decode(cursor))
    } catch (_: IllegalArgumentException) {
        null
    }

fun ListingCursor.toApi(): String = encode("$rank $key $listingId")

/** The listing's place in [cursor], or null if it can't be read, as [productCursor] reads one */
fun listingCursor(cursor: String): ListingCursor? =
    placeIn(cursor)?.let { (rank, key, id) ->
        uuid(id).getOr(null)?.let { listingId -> ListingCursor(rank, key, listingId) }
    }

fun ProductCursor.toApi(): String = encode("$rank $key $productId")

/** The product's place in [cursor], or null if it can't be read */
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

fun OrderCursor.toApi(): String = encode("$placedAt $orderId")

/** The order's place in [cursor], or null if it can't be read */
fun orderCursor(cursor: String): OrderCursor? =
    decode(cursor)?.split(" ")?.takeIf { it.size == 2 }?.let { (placedAt, orderId) ->
        try {
            OrderCursor(Instant.parse(placedAt), OrderId(Uuid.parse(orderId)))
        } catch (_: IllegalArgumentException) {
            null
        }
    }

fun DeadLetterCursor.toApi(): String = encode("$deadLetteredAt $deadLetterId")

/** The dead letter's place in [cursor], or null if it can't be read */
fun deadLetterCursor(cursor: String): DeadLetterCursor? =
    decode(cursor)?.split(" ")?.takeIf { it.size == 2 }?.let { (deadLetteredAt, deadLetterId) ->
        try {
            DeadLetterCursor(Instant.parse(deadLetteredAt), DeadLetterId(Uuid.parse(deadLetterId)))
        } catch (_: IllegalArgumentException) {
            null
        }
    }

fun ProductSalesCursor.toApi(): String = encode("$unitsSold $productId")

/** The product's place among the sales in [cursor], or null if it can't be read */
fun productSalesCursor(cursor: String): ProductSalesCursor? =
    decode(cursor)?.split(" ")?.takeIf { it.size == 2 }?.let { (unitsSold, productId) ->
        unitsSold.toIntOrNull()?.let { units ->
            ProductId.of(productId).getOr(null)?.let { id -> ProductSalesCursor(units, id) }
        }
    }

fun ProductHistoryCursor.toApi(): String = encode("$version")

/** The place in a product's history in [cursor], or null if it can't be read */
fun productHistoryCursor(cursor: String): ProductHistoryCursor? =
    decode(cursor)?.toIntOrNull()?.let(::ProductHistoryCursor)

fun EntityHistoryCursor.toApi(): String = encode("$sequenceNumber")

/** The place in an entity's log in [cursor], or null if it can't be read */
fun entityHistoryCursor(cursor: String): EntityHistoryCursor? =
    decode(cursor)?.toIntOrNull()?.let(::EntityHistoryCursor)
