package io.dfox.commerce.infrastructure.messaging.kafka

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.binding
import com.github.michaelbull.result.mapError
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.published.ProductText
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import io.dfox.commerce.domain.catalog.published.Sku
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import java.math.BigDecimal
import java.util.Currency
import java.util.Locale
import java.util.UUID
import kotlin.time.Instant
import kotlin.time.toJavaInstant
import kotlin.time.toKotlinInstant
import kotlin.uuid.Uuid
import kotlin.uuid.toJavaUuid
import kotlin.uuid.toKotlinUuid
import io.dfox.commerce.avro.Money as AvroMoney
import io.dfox.commerce.avro.ProductText as AvroProductText

// The values that several families share. Avro's own logical types carry IDs and times, and the
// rest are records in common.avdl. A value read back is checked as the domain checks it.

internal fun Uuid.toAvro(): UUID = toJavaUuid()

internal fun UUID.toUuid(): Uuid = toKotlinUuid()

internal fun Instant.toAvro(): java.time.Instant = toJavaInstant()

internal fun java.time.Instant.toInstant(): Instant = toKotlinInstant()

/** The amount is written as a decimal string, since Avro's decimals fix their places in the schema */
internal fun Money.toAvro(): AvroMoney =
    AvroMoney.newBuilder()
        .setAmount(amount.toPlainString())
        .setCurrency(currency.currencyCode)
        .build()

internal fun AvroMoney.toMoney(): Result<Money, EventDecodeFailed> =
    Money.of(BigDecimal(amount), Currency.getInstance(currency))
        .mapError { error -> EventDecodeFailed("Invalid money $amount $currency: $error") }

internal fun String.toSku(): Result<Sku, EventDecodeFailed> =
    Sku.of(this).mapError { error -> EventDecodeFailed("Invalid SKU $this: $error") }

/** Each language's text, keyed by its tag, such as "es-MX" */
internal fun ProductTranslations.toAvro(): Map<String, AvroProductText> =
    byLocale.entries.associate { (locale, text) ->
        locale.toLanguageTag() to AvroProductText.newBuilder()
            .setName(text.name)
            .setDescription(text.description)
            .build()
    }

internal fun Map<String, AvroProductText>.toTranslations(): Result<ProductTranslations, EventDecodeFailed> =
    binding {
        val byLocale = entries.associate { (tag, text) ->
            val valid = ProductText.of(text.name, text.description)
                .mapError { errors -> EventDecodeFailed("Invalid text for $tag: $errors") }
                .bind()
            Locale.forLanguageTag(tag) to valid
        }
        ProductTranslations.of(byLocale)
            .mapError { errors -> EventDecodeFailed("Invalid translations: $errors") }
            .bind()
    }
