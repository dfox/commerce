package io.dfox.commerce.infrastructure.avro

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.binding
import com.github.michaelbull.result.mapError
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.attribute.AttributeNames
import io.dfox.commerce.domain.catalog.family.VariantValues
import io.dfox.commerce.domain.catalog.product.ProductAttributes
import io.dfox.commerce.domain.catalog.published.ProductText
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import io.dfox.commerce.domain.catalog.published.Sku
import io.dfox.commerce.domain.catalog.showcase.ShowcaseName
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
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

/**
 * Writes an ID as Avro's uuid type.
 *
 * @return the same UUID, as Java's type
 */
internal fun Uuid.toAvro(): UUID = toJavaUuid()

/**
 * Reads an ID that Avro's uuid type holds.
 *
 * @return the same UUID, as Kotlin's type
 */
internal fun UUID.toUuid(): Uuid = toKotlinUuid()

/**
 * Writes a time as Avro's timestamp type.
 *
 * @return the same time, as Java's type
 */
internal fun Instant.toAvro(): java.time.Instant = toJavaInstant()

/**
 * Reads a time that Avro's timestamp type holds.
 *
 * @return the same time, as Kotlin's type
 */
internal fun java.time.Instant.toInstant(): Instant = toKotlinInstant()

/**
 * Writes an amount as the record that events share. The amount is a decimal string, since Avro's
 * decimals fix their places in the schema.
 *
 * @return the amount's record
 */
internal fun Money.toAvro(): AvroMoney =
    AvroMoney.newBuilder()
        .setAmount(amount.toPlainString())
        .setCurrency(currency.currencyCode)
        .build()

/**
 * Reads an amount, checking it as the domain checks it.
 *
 * @return the amount, or an [EventDecodeFailed] if it isn't a number, its currency isn't one, or the
 * domain refuses it
 */
internal fun AvroMoney.toMoney(): Result<Money, EventDecodeFailed> {
    val number = amount.toBigDecimalOrNull()
        ?: return Err(EventDecodeFailed("Invalid money $amount $currency: the amount isn't a number"))
    val code = Currency.getAvailableCurrencies().find { known -> known.currencyCode == currency }
        ?: return Err(EventDecodeFailed("Invalid money $amount $currency: no such currency"))
    return Money.of(number, code)
        .mapError { error -> EventDecodeFailed("Invalid money $amount $currency: $error") }
}

/**
 * Reads a SKU, checking it as the domain checks it.
 *
 * @return the SKU, or an [EventDecodeFailed] if the domain refuses it
 */
internal fun String.toSku(): Result<Sku, EventDecodeFailed> =
    Sku.of(this).mapError { error -> EventDecodeFailed("Invalid SKU $this: $error") }

/**
 * Reads a showcase's name, checking it as the domain checks it.
 *
 * @return the name, or an [EventDecodeFailed] if the domain refuses it
 */
internal fun String.toShowcaseName(): Result<ShowcaseName, EventDecodeFailed> =
    ShowcaseName.of(this).mapError { error -> EventDecodeFailed("Invalid showcase name $this: $error") }

/**
 * Writes a product's text in each language.
 *
 * @return each language's text, keyed by its tag, such as "es-MX"
 */
internal fun ProductTranslations.toAvro(): Map<String, AvroProductText> =
    byLocale.entries.associate { (locale, text) ->
        locale.toLanguageTag() to AvroProductText.newBuilder()
            .setName(text.name)
            .setDescription(text.description)
            .build()
    }

/**
 * Reads a product's text in each language, checking it as the domain checks it.
 *
 * @return the translations, or an [EventDecodeFailed] if the domain refuses them
 */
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

/**
 * Writes a product's attributes.
 *
 * @return each attribute's values, keyed by the attribute's ID
 */
internal fun ProductAttributes.toAvro(): Map<String, List<String>> =
    byAttribute.entries.associate { (id, values) -> id.toString() to values.map { it.value } }

/**
 * Reads a product's attributes, checking them as the domain checks them.
 *
 * @return the attributes, or an [EventDecodeFailed] if the domain refuses them
 */
internal fun Map<String, List<String>>.toAttributes(): Result<ProductAttributes, EventDecodeFailed> =
    binding {
        val byAttribute = entries.associate { (id, values) ->
            val validId = AttributeId.of(id)
                .mapError { error -> EventDecodeFailed("Invalid attribute ID $id: $error") }
                .bind()
            validId to values
        }
        ProductAttributes.parse(byAttribute)
            .mapError { errors -> EventDecodeFailed("Invalid attributes: $errors") }
            .bind()
    }

/**
 * Writes a variant's values.
 *
 * @return the variant's value for each attribute, keyed by the attribute's ID
 */
internal fun VariantValues.toAvro(): Map<String, String> =
    byAttribute.entries.associate { (id, value) -> id.toString() to value.value }

/**
 * Reads a variant's values, checking them as the domain checks them.
 *
 * @return the values, or an [EventDecodeFailed] if the domain refuses them
 */
internal fun Map<String, String>.toVariantValues(): Result<VariantValues, EventDecodeFailed> =
    binding {
        val byAttribute = entries.associate { (id, value) ->
            val validId = AttributeId.of(id)
                .mapError { error -> EventDecodeFailed("Invalid attribute ID $id: $error") }
                .bind()
            validId to value
        }
        VariantValues.parse(byAttribute)
            .mapError { errors -> EventDecodeFailed("Invalid variant values: $errors") }
            .bind()
    }

/**
 * Writes an attribute's name in each language.
 *
 * @return each language's name, keyed by its tag
 */
internal fun AttributeNames.toAvro(): Map<String, String> =
    byLocale.entries.associate { (locale, name) -> locale.toLanguageTag() to name }

/**
 * Reads an attribute's names, checking them as the domain checks them.
 *
 * @return the names, or an [EventDecodeFailed] if the domain refuses them
 */
internal fun Map<String, String>.toAttributeNames(): Result<AttributeNames, EventDecodeFailed> =
    AttributeNames.parse(this).mapError { errors -> EventDecodeFailed("Invalid attribute names: $errors") }
