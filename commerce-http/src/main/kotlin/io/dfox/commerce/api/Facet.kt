package io.dfox.commerce.api

import io.dfox.commerce.service.sales.cart.FacetView
import java.util.Locale
import kotlin.uuid.Uuid

/**
 * An attribute the product list can be narrowed by, with its [name] in the language the client
 * asked for. Each value's count is how many listings have it, a family being one, counting what's picked for the other
 * attributes but not for this one.
 */
data class Facet(
    val attributeId: Uuid,
    val name: String,
    val values: List<FacetValue>
)

data class FacetValue(
    val value: String,
    val count: Int,
    val picked: Boolean
)

/** Each facet, in the order of their names in the client's language */
fun List<FacetView>.toApi(languages: List<Locale.LanguageRange>): List<Facet> = map { it.toApi(languages) }.sortedBy { it.name }

fun FacetView.toApi(languages: List<Locale.LanguageRange>): Facet =
    Facet(
        attributeId = attribute.id.value,
        name = attribute.names.nameFor(languages),
        values = values.map { FacetValue(it.value.value, it.count, it.picked) }
    )
