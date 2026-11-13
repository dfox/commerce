package io.dfox.commerce.api

import io.dfox.commerce.domain.catalog.attribute.AttributeCursor
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import java.util.Locale
import kotlin.time.Instant
import kotlin.uuid.Uuid
import io.dfox.commerce.domain.catalog.attribute.Attribute as DomainAttribute

/**
 * An attribute, such as Color, as an admin sees it. [name] is in the language the client asked
 * for, and [names] holds it in every language, keyed by language tag, for editing it. [version] is
 * sent back with a change to it.
 */
data class Attribute(
    val id: Uuid,
    val version: Int,
    val name: String,
    val names: Map<String, String>
)

/** [names] is keyed by language tag, and needs one in English */
data class CreateAttribute(val names: Map<String, String>)

/** [version] is the one that was read, and [names] are as in [CreateAttribute] */
data class RenameAttribute(val version: Int, val names: Map<String, String>)

fun DomainAttribute.toApi(languages: List<Locale.LanguageRange>): Attribute =
    Attribute(
        id = id.value,
        version = version,
        name = names.nameFor(languages),
        names = names.byLocale.entries.associate { (locale, name) -> locale.toLanguageTag() to name }
    )

fun AttributeCursor.toApi(): String = encode("$createdAt $attributeId")

/** The attribute's place in [cursor], or null if it can't be read */
fun attributeCursor(cursor: String): AttributeCursor? =
    decode(cursor)?.split(" ")?.takeIf { it.size == 2 }?.let { (createdAt, attributeId) ->
        try {
            AttributeCursor(Instant.parse(createdAt), AttributeId(Uuid.parse(attributeId)))
        } catch (_: IllegalArgumentException) {
            null
        }
    }
