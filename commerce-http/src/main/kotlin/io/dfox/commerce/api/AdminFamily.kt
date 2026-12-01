package io.dfox.commerce.api

import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.service.catalog.family.NewVariant
import io.dfox.commerce.service.catalog.family.ProductFamilyView
import java.math.BigDecimal
import java.util.Locale
import kotlin.uuid.Uuid

/**
 * What an admin sees of a family.
 *
 * @property id the family's ID
 * @property version what a change to it sends back
 * @property name its name, in the language that the client asked for
 * @property translations its text in every language, by language tag, for editing it
 * @property attributes what its products differ by, in the order they're chosen
 * @property products its products
 */
data class AdminFamily(
    val id: Uuid,
    val version: Int,
    val name: String,
    val translations: Map<String, ProductText>,
    val attributes: List<AdminFamilyAttribute>,
    val products: List<AdminFamilyProduct>
)

/**
 * An attribute a family's products differ by.
 *
 * @property attributeId the attribute
 * @property name its name, in the language that the client asked for
 */
data class AdminFamilyAttribute(val attributeId: Uuid, val name: String)

/**
 * One of a family's products.
 *
 * @property id the product's ID
 * @property sku the code the shop knows it by
 * @property name its name, in the language that the client asked for
 * @property price what it costs
 * @property values its value for each of the family's attributes, by the attribute's ID
 * @property joined whether the product has joined the family, which it hasn't if adding it stopped
 * part way, which adding it again finishes
 */
data class AdminFamilyProduct(
    val id: Uuid,
    val sku: String,
    val name: String,
    val price: Money,
    val values: Map<Uuid, String>,
    val joined: Boolean
)

/**
 * A value for one of the attributes a family's products differ by.
 *
 * @property attributeId the attribute
 * @property value the value
 */
data class FamilyValue(val attributeId: Uuid, val value: String)

/**
 * A request to make a family from a product.
 *
 * @property productId the product
 * @property values its values for what the family's products will differ by, in that order
 */
data class CreateFamily(val productId: Uuid, val values: List<FamilyValue>)

/**
 * A request to change a family's text.
 *
 * @property version the family's version that was read, as in each change to a family
 * @property translations its text in each language, by language tag
 */
data class UpdateFamilyText(val version: Int, val translations: Map<String, ProductText>)

/**
 * A request to change what a family's products differ by.
 *
 * @property version the family's version that was read
 * @property attributes what they'll differ by, in the order a shopper chooses them
 */
data class ChangeFamilyAttributes(val version: Int, val attributes: List<Uuid>)

/**
 * A request to put a product that exists already in a family.
 *
 * @property version the family's version that was read
 * @property sku the product's SKU
 * @property values its values for what the family's products differ by
 */
data class AddFamilyProduct(
    val version: Int,
    val sku: String,
    val values: List<FamilyValue>
)

/**
 * A request to make a new product, as [CreateProduct] does, and put it in a family.
 *
 * @property version the family's version that was read
 * @property sku as in [CreateProduct]
 * @property translations as in [CreateProduct]
 * @property attributes as in [CreateProduct], which needn't hold [values]
 * @property price as in [CreateProduct]
 * @property values its values for what the family's products differ by
 */
data class AddFamilyVariant(
    val version: Int,
    val sku: String,
    val translations: Map<String, ProductText>,
    val attributes: List<ProductAttributeInput>,
    val price: BigDecimal,
    val values: List<FamilyValue>
) {
    /**
     * Turns the request into what the product is made with.
     *
     * @return the new product
     */
    fun toInput(): NewVariant =
        NewVariant(
            sku,
            texts = translations.toInput(),
            attributes = attributes.toInput(),
            price,
            values = values.toValues()
        )
}

/**
 * Turns a request's values into what a family is changed with.
 *
 * @return each value by its attribute, in the order given
 */
fun List<FamilyValue>.toValues(): Map<AttributeId, String> = associate { AttributeId(it.attributeId) to it.value }

/**
 * Maps a family for the admin.
 *
 * @param languages the languages the client asked for, in order of preference
 * @return its [AdminFamily], with its text, and each name, in the first of [languages] it has
 */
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
