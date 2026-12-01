package io.dfox.commerce.api

import kotlin.uuid.Uuid

/**
 * A failure the client can explain to the user. The client owns the wording, so this holds only
 * a stable code and the values needed to fill in the message.
 *
 * @property code a stable name for which failure it is
 */
sealed class ApiError(val code: String) {
    /**
     * A quantity was below one, or above the most allowed.
     *
     * @property quantity the quantity asked for
     */
    data class InvalidQuantity(val quantity: Int): ApiError("INVALID_QUANTITY")

    /**
     * Adding to an item would take its quantity past the most allowed.
     *
     * @property existingQuantity how many the cart already has
     * @property requestedQuantity how many more were asked for
     */
    data class QuantityLimitExceeded(
        val existingQuantity: Int,
        val requestedQuantity: Int
    ): ApiError("QUANTITY_LIMIT_EXCEEDED")

    /**
     * There isn't enough stock for what was asked.
     *
     * @property shortages each product that's short
     */
    data class InsufficientStock(val shortages: List<Shortage>): ApiError("INSUFFICIENT_STOCK")

    /** The cart changed since the version given, or since its checkout started, which ended the checkout */
    data object CartChanged: ApiError("CART_CHANGED")

    /** The cart has nothing to check out */
    data object CartEmpty: ApiError("CART_EMPTY")

    /** A checkout holds the cart, so it can't change until that checkout ends */
    data object CheckoutInProgress: ApiError("CHECKOUT_IN_PROGRESS")

    /** The cart already records this version of the product, or a later one */
    data object ChangesAlreadyAcknowledged: ApiError("CHANGES_ALREADY_ACKNOWLEDGED")

    /** The product hasn't reached the version given */
    data object InvalidProductVersion: ApiError("INVALID_PRODUCT_VERSION")

    /** The checkout was paid for already */
    data object CheckoutCompleted: ApiError("CHECKOUT_COMPLETED")

    /** The checkout was cancelled */
    data object CheckoutCancelled: ApiError("CHECKOUT_CANCELLED")

    /** The checkout ran out before it was paid for */
    data object CheckoutExpired: ApiError("CHECKOUT_EXPIRED")

    /**
     * The card's issuer refused the payment.
     *
     * @property reason the name of a domain [DeclineReason][io.dfox.commerce.domain.payments.DeclineReason]
     */
    data class PaymentDeclined(val reason: String): ApiError("PAYMENT_DECLINED")

    /** The payment processor doesn't know the payment method */
    data object InvalidPaymentMethod: ApiError("INVALID_PAYMENT_METHOD")

    /** The payment processor can't be reached, so trying again later may work */
    data object PaymentUnavailable: ApiError("PAYMENT_UNAVAILABLE")

    /**
     * Products in the cart are gone, so they have no names to show.
     *
     * @property productIds the products
     */
    data class ProductsNotFound(val productIds: List<Uuid>): ApiError("PRODUCTS_NOT_FOUND")

    /**
     * A product's fields aren't valid.
     *
     * @property problems what's wrong with each
     */
    data class InvalidProduct(val problems: List<FieldProblem>): ApiError("INVALID_PRODUCT")

    /**
     * Another product already has the SKU.
     *
     * @property sku the SKU
     */
    data class DuplicateSku(val sku: String): ApiError("DUPLICATE_SKU")

    /** The product changed since the version given */
    data object ProductChanged: ApiError("PRODUCT_CHANGED")

    /**
     * An attribute's fields aren't valid.
     *
     * @property problems what's wrong with each
     */
    data class InvalidAttribute(val problems: List<FieldProblem>): ApiError("INVALID_ATTRIBUTE")

    /** The attribute changed since the version given */
    data object AttributeChanged: ApiError("ATTRIBUTE_CHANGED")

    /**
     * A product was given values for attributes that don't exist.
     *
     * @property attributeIds the attributes
     */
    data class AttributesNotFound(val attributeIds: List<Uuid>): ApiError("ATTRIBUTES_NOT_FOUND")

    /** The file isn't a JPEG, PNG or WebP */
    data object UnsupportedPhotoType: ApiError("UNSUPPORTED_PHOTO_TYPE")

    /**
     * The file is larger than a photo may be.
     *
     * @property maxSize the most bytes a photo may have
     */
    data class PhotoTooLarge(val maxSize: Int): ApiError("PHOTO_TOO_LARGE")

    /**
     * A product was given photos that were never uploaded.
     *
     * @property photoIds the photos
     */
    data class PhotosNotFound(val photoIds: List<Uuid>): ApiError("PHOTOS_NOT_FOUND")

    /** The product shows the photo already */
    data object PhotoAlreadyAdded: ApiError("PHOTO_ALREADY_ADDED")

    /**
     * The product can't show any more photos.
     *
     * @property maxPhotos the most it can show
     */
    data class PhotoLimitReached(val maxPhotos: Int): ApiError("PHOTO_LIMIT_REACHED")

    /** The product doesn't show the photo */
    data object PhotoNotOnProduct: ApiError("PHOTO_NOT_ON_PRODUCT")

    /** A new order didn't hold each of the product's photos once */
    data object InvalidPhotoOrder: ApiError("INVALID_PHOTO_ORDER")

    /**
     * A showcase was given a product that doesn't exist.
     *
     * @property productId the product
     */
    data class ProductNotFound(val productId: Uuid): ApiError("PRODUCT_NOT_FOUND")

    /** The showcase changed since the version given */
    data object ShowcaseChanged: ApiError("SHOWCASE_CHANGED")

    /** The showcase shows the product already, and can only show it once */
    data object ProductAlreadyShown: ApiError("PRODUCT_ALREADY_SHOWN")

    /**
     * The showcase can't show any more products.
     *
     * @property maxProducts the most it can show
     */
    data class ShowcaseFull(val maxProducts: Int): ApiError("SHOWCASE_FULL")

    /** The showcase doesn't show the product */
    data object ProductNotShown: ApiError("PRODUCT_NOT_SHOWN")

    /** A new order didn't hold each of the showcase's products once */
    data object InvalidShowcaseOrder: ApiError("INVALID_SHOWCASE_ORDER")

    /**
     * A family's text or values aren't valid.
     *
     * @property problems what's wrong with each
     */
    data class InvalidFamily(val problems: List<FieldProblem>): ApiError("INVALID_FAMILY")

    /** The family changed since the version given */
    data object FamilyChanged: ApiError("FAMILY_CHANGED")

    /**
     * A family's products must differ by at least one attribute, and at most [maxAttributes].
     *
     * @property maxAttributes the most they can differ by
     */
    data class InvalidFamilyAttributes(val maxAttributes: Int): ApiError("INVALID_FAMILY_ATTRIBUTES")

    /**
     * The family can't list any more products.
     *
     * @property maxProducts the most it can list
     */
    data class FamilyFull(val maxProducts: Int): ApiError("FAMILY_FULL")

    /**
     * Another of the family's products has the same values.
     *
     * @property productId the other product
     */
    data class DuplicateVariant(val productId: Uuid): ApiError("DUPLICATE_VARIANT")

    /**
     * A product needs exactly one value for each attribute its family's products differ by, and
     * doesn't have one.
     *
     * @property attributeIds the attributes it has no single value for
     */
    data class VariantValuesMissing(val attributeIds: List<Uuid>): ApiError("VARIANT_VALUES_MISSING")

    /** The family lists the product already, with other values */
    data object ProductAlreadyInFamily: ApiError("PRODUCT_ALREADY_IN_FAMILY")

    /** The product joined another family before, and a product is only ever in one */
    data object ProductInAnotherFamily: ApiError("PRODUCT_IN_ANOTHER_FAMILY")

    /**
     * No product has the SKU that a family was given.
     *
     * @property sku the SKU
     */
    data class SkuNotFound(val sku: String): ApiError("SKU_NOT_FOUND")

    /** The order changed since the version given */
    data object OrderChanged: ApiError("ORDER_CHANGED")

    /** A return named no items */
    data object NothingToReturn: ApiError("NOTHING_TO_RETURN")

    /** The request that started a return was sent again with other items */
    data object ReturnRequestReused: ApiError("RETURN_REQUEST_REUSED")

    /**
     * A return asked for more of a product than can still come back.
     *
     * @property productId the product
     * @property returnable how many can still come back
     */
    data class ReturnExceedsPurchase(val productId: Uuid, val returnable: Int): ApiError("RETURN_EXCEEDS_PURCHASE")

    /**
     * Receiving the stock would take a product past the most it can count.
     *
     * @property onHand how many it has
     * @property received how many more were to come in
     */
    data class StockLimitExceeded(val onHand: Int, val received: Int): ApiError("STOCK_LIMIT_EXCEEDED")

    /** It has already been replayed or dismissed */
    data object DeadLetterClosed: ApiError("DEAD_LETTER_CLOSED")

    /** Someone else replayed or dismissed it at the same moment */
    data object DeadLetterChanged: ApiError("DEAD_LETTER_CHANGED")

    /**
     * An earlier dead letter is waiting with the same key, so it has to be dealt with first.
     *
     * @property earlierId the earlier dead letter
     */
    data class EarlierDeadLetterWaiting(val earlierId: Uuid): ApiError("EARLIER_DEAD_LETTER_WAITING")

    /**
     * Replaying it failed, so it's still waiting.
     *
     * @property reason why, in the words of whatever failed
     */
    data class ReplayFailed(val reason: String): ApiError("REPLAY_FAILED")

    /**
     * The reason for dismissing a dead letter is missing or too long.
     *
     * @property problems what's wrong with it
     */
    data class InvalidDismissal(val problems: List<FieldProblem>): ApiError("INVALID_DISMISSAL")

    /**
     * What was typed to find products can't be a query, such as one that's too long.
     *
     * @property problems what's wrong with it
     */
    data class InvalidQuery(val problems: List<FieldProblem>): ApiError("INVALID_QUERY")

    /**
     * A product that hasn't enough stock.
     *
     * @property productId the product
     * @property name its name, in the language the client asked for
     * @property available how many are available
     */
    data class Shortage(
        val productId: Uuid,
        val name: String,
        val available: Int
    )
}
