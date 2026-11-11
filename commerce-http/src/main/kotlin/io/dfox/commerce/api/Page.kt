package io.dfox.commerce.api

import com.github.michaelbull.result.getOr
import io.dfox.commerce.domain.catalog.published.Sku
import io.dfox.commerce.domain.operations.deadletter.DeadLetterCursor
import io.dfox.commerce.domain.operations.deadletter.DeadLetterId
import io.dfox.commerce.domain.sales.order.OrderCursor
import io.dfox.commerce.domain.sales.published.OrderId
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
private fun encode(text: String): String = Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray())

private fun decode(cursor: String): String? =
    try {
        String(Base64.getUrlDecoder().decode(cursor))
    } catch (_: IllegalArgumentException) {
        null
    }

fun Sku.toCursor(): String = encode(value)

/** The SKU in [cursor], or null if it can't be read */
fun skuCursor(cursor: String): Sku? = decode(cursor)?.let { Sku.of(it).getOr(null) }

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
