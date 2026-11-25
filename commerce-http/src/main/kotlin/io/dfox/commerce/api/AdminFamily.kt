package io.dfox.commerce.api

import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.service.catalog.family.NewVariant
import io.dfox.commerce.service.catalog.family.ProductFamilyView
import java.math.BigDecimal
import java.util.Locale
import kotlin.uuid.Uuid

/**
 * What an admin sees of a family. [name] is in the language that the client asked for, and
 * [translations] holds the text in every language for editing it. [attributes] are what its
 * products differ by, in the order they're chosen. [version] is sent back with a change to it.
 */
data class AdminFamily(
    val id: Uuid,
    val version: Int,
    val name: String,
    val translations: Map<String, ProductText>,
    val attributes: List<AdminFamilyAttribute>,
    val products: List<AdminFamilyProduct>
)

data class AdminFamilyAttribute(val attributeId: Uuid, val name: String)

/** [values] are by the attribute's ID. It hasn't [joined] if adding it stopped part way, which adding it again finishes. */
data class AdminFamilyProduct(
    val id: Uuid,
    val sku: String,
    val name: String,
    val price: Money,
    val values: Map<Uuid, String>,
    val joined: Boolean
)

/** A value for one of the attributes a family's products differ by */
data class FamilyValue(val attributeId: Uuid, val value: String)

/** Makes a family from a product, with its [values] for what the family's products will differ by, in that order */
data class CreateFamily(val productId: Uuid, val values: List<FamilyValue>)

/** [version] is the one that was read, as in each change to a family */
data class UpdateFamilyText(val version: Int, val translations: Map<String, ProductText>)

data class ChangeFamilyAttributes(val version: Int, val attributes: List<Uuid>)

/** Puts the product with [sku], which exists already, in a family */
data class AddFamilyProduct(
    val version: Int,
    val sku: String,
    val values: List<FamilyValue>
)

/** Makes a new product, as [CreateProduct] does, and puts it in a family. [attributes] needn't hold [values]. */
data class AddFamilyVariant(
    val version: Int,
    val sku: String,
    val translations: Map<String, ProductText>,
    val attributes: List<ProductAttributeInput>,
    val price: BigDecimal,
    val values: List<FamilyValue>
) {
    fun toInput(): NewVariant =
        NewVariant(
            sku,
            texts = translations.toInput(),
            attributes = attributes.toInput(),
            price,
            values = values.toValues()
        )
}

/** Each value by its attribute, in the order given */
fun List<FamilyValue>.toValues(): Map<AttributeId, String> = associate { AttributeId(it.attributeId) to it.value }

fun ProductFamilyView.toApi(languages: List<Locale.LanguageRange>): AdminFamily =
    AdminFamily(
        id = family.id.value,
        version = family.version,
        name = family.translations.textFor(languages).name,
        translations = family.translations.toApi(),
        attributes = family.attributes.map { id ->
            AdminFamilyAttribute(id.value, attributes.getValue(id).names.nameFor(languages))
        },
        products = products.map { product ->
            AdminFamilyProduct(
                id = product.id.value,
                sku = product.sku.value,
                name = product.translations.textFor(languages).name,
                price = product.price.toApi(),
                // The view's products are all ones the family lists
                values = family.valuesOf(product.id)?.toApi().orEmpty(),
                joined = family.has(product)
            )
        }
    )
