package io.dfox.commerce.api

import io.dfox.commerce.domain.catalog.attribute.AttributeCursor
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import java.util.Locale
import kotlin.time.Instant
import kotlin.uuid.Uuid
import io.dfox.commerce.domain.catalog.attribute.Attribute as DomainAttribute

/**
 * An attribute, such as Color, as an admin sees it.
 *
 * @property id the attribute's ID
 * @property version what a change to it sends back
 * @property name its name, in the language the client asked for
 * @property names its name in every language, keyed by language tag, for editing it
 */
data class Attribute(
    val id: Uuid,
    val version: Int,
    val name: String,
    val names: Map<String, String>
)

/**
 * A request to make an attribute.
 *
 * @property names its name in each language, keyed by language tag, which needs one in English
 */
data class CreateAttribute(val names: Map<String, String>)

/**
 * A request to change an attribute's names.
 *
 * @property version the attribute's version that was read
 * @property names as in [CreateAttribute]
 */
data class RenameAttribute(val version: Int, val names: Map<String, String>)

/**
 * Maps an attribute for the admin.
 *
 * @param languages the languages the client asked for, in order of preference
 * @return its [Attribute], named in the first of [languages] it has
 */
fun DomainAttribute.toApi(languages: List<Locale.LanguageRange>): Attribute =
    Attribute(
        id = id.value,
        version = version,
        name = names.nameFor(languages),
        names = names.byLocale.entries.associate { (locale, name) -> locale.toLanguageTag() to name }
    )

/**
 * Writes an attribute's place in a list for clients, which [attributeCursor] reads back.
 *
 * @return the cursor, which the client treats as opaque
 */
fun AttributeCursor.toApi(): String = encode("$createdAt $attributeId")

/**
 * Reads an attribute's place in a list.
 *
 * @param cursor the cursor, as the client sent it
 * @return the place, or null if it can't be read
 */
fun attributeCursor(cursor: String): AttributeCursor? =
    decode(cursor)?.split(" ")?.takeIf { it.size == 2 }?.let { (createdAt, attributeId) ->
        try {
            AttributeCursor(Instant.parse(createdAt), AttributeId(Uuid.parse(attributeId)))
        } catch (_: IllegalArgumentException) {
            null
        }
    }
