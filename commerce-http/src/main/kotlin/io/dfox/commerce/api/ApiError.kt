package io.dfox.commerce.api

import kotlin.uuid.Uuid

/**
 * A failure the client can explain to the user. The client owns the wording, so this holds only
 * a stable [code] and the values needed to fill in the message.
 */
sealed class ApiError(val code: String) {
    data class InvalidQuantity(val quantity: Int): ApiError("INVALID_QUANTITY")

    data class QuantityLimitExceeded(
        val existingQuantity: Int,
        val requestedQuantity: Int
    ): ApiError("QUANTITY_LIMIT_EXCEEDED")

    data class InsufficientStock(val shortages: List<Shortage>): ApiError("INSUFFICIENT_STOCK")

    data object CartChanged: ApiError("CART_CHANGED")

    data object CartEmpty: ApiError("CART_EMPTY")

    data object CheckoutInProgress: ApiError("CHECKOUT_IN_PROGRESS")

    /** The cart already records this version of the product, or a later one */
    data object ChangesAlreadyAcknowledged: ApiError("CHANGES_ALREADY_ACKNOWLEDGED")

    /** The product hasn't reached the version given */
    data object InvalidProductVersion: ApiError("INVALID_PRODUCT_VERSION")

    data object CheckoutCompleted: ApiError("CHECKOUT_COMPLETED")

    data object CheckoutCancelled: ApiError("CHECKOUT_CANCELLED")

    data object CheckoutExpired: ApiError("CHECKOUT_EXPIRED")

    /** [reason] is the name of a domain DeclineReason */
    data class PaymentDeclined(val reason: String): ApiError("PAYMENT_DECLINED")

    data object InvalidPaymentMethod: ApiError("INVALID_PAYMENT_METHOD")

    data object PaymentUnavailable: ApiError("PAYMENT_UNAVAILABLE")

    /** The products are gone, so they have no names to show */
    data class ProductsNotFound(val productIds: List<Uuid>): ApiError("PRODUCTS_NOT_FOUND")

    data class InvalidProduct(val problems: List<FieldProblem>): ApiError("INVALID_PRODUCT")

    data class DuplicateSku(val sku: String): ApiError("DUPLICATE_SKU")

    data object ProductChanged: ApiError("PRODUCT_CHANGED")

    data class InvalidAttribute(val problems: List<FieldProblem>): ApiError("INVALID_ATTRIBUTE")

    data object AttributeChanged: ApiError("ATTRIBUTE_CHANGED")

    /** A product was given values for attributes that don't exist */
    data class AttributesNotFound(val attributeIds: List<Uuid>): ApiError("ATTRIBUTES_NOT_FOUND")

    /** The file isn't a JPEG, PNG or WebP */
    data object UnsupportedPhotoType: ApiError("UNSUPPORTED_PHOTO_TYPE")

    /** The file is over [maxSize] bytes */
    data class PhotoTooLarge(val maxSize: Int): ApiError("PHOTO_TOO_LARGE")

    /** A product was given photos that were never uploaded */
    data class PhotosNotFound(val photoIds: List<Uuid>): ApiError("PHOTOS_NOT_FOUND")

    data object PhotoAlreadyAdded: ApiError("PHOTO_ALREADY_ADDED")

    data class PhotoLimitReached(val maxPhotos: Int): ApiError("PHOTO_LIMIT_REACHED")

    data object PhotoNotOnProduct: ApiError("PHOTO_NOT_ON_PRODUCT")

    /** A new order didn't hold each of the product's photos once */
    data object InvalidPhotoOrder: ApiError("INVALID_PHOTO_ORDER")

    /** A showcase was given a product that doesn't exist */
    data class ProductNotFound(val productId: Uuid): ApiError("PRODUCT_NOT_FOUND")

    data object ShowcaseChanged: ApiError("SHOWCASE_CHANGED")

    data object ProductAlreadyShown: ApiError("PRODUCT_ALREADY_SHOWN")

    data class ShowcaseFull(val maxProducts: Int): ApiError("SHOWCASE_FULL")

    data object ProductNotShown: ApiError("PRODUCT_NOT_SHOWN")

    /** A new order didn't hold each of the showcase's products once */
    data object InvalidShowcaseOrder: ApiError("INVALID_SHOWCASE_ORDER")

    /** A family's text or values aren't valid */
    data class InvalidFamily(val problems: List<FieldProblem>): ApiError("INVALID_FAMILY")

    data object FamilyChanged: ApiError("FAMILY_CHANGED")

    /** A family's products must differ by 1 to [maxAttributes] attributes */
    data class InvalidFamilyAttributes(val maxAttributes: Int): ApiError("INVALID_FAMILY_ATTRIBUTES")

    data class FamilyFull(val maxProducts: Int): ApiError("FAMILY_FULL")

    /** Another of the family's products, [productId], has the same values */
    data class DuplicateVariant(val productId: Uuid): ApiError("DUPLICATE_VARIANT")

    /** A product needs exactly one value for each of [attributeIds], which its family's products differ by */
    data class VariantValuesMissing(val attributeIds: List<Uuid>): ApiError("VARIANT_VALUES_MISSING")

    /** The family lists the product already, with other values */
    data object ProductAlreadyInFamily: ApiError("PRODUCT_ALREADY_IN_FAMILY")

    data object ProductInAnotherFamily: ApiError("PRODUCT_IN_ANOTHER_FAMILY")

    data class SkuNotFound(val sku: String): ApiError("SKU_NOT_FOUND")

    data object OrderChanged: ApiError("ORDER_CHANGED")

    data object NothingToReturn: ApiError("NOTHING_TO_RETURN")

    /** The request that started a return was sent again with other items */
    data object ReturnRequestReused: ApiError("RETURN_REQUEST_REUSED")

    /** [returnable] is how many of the product can still come back */
    data class ReturnExceedsPurchase(val productId: Uuid, val returnable: Int): ApiError("RETURN_EXCEEDS_PURCHASE")

    data class StockLimitExceeded(val onHand: Int, val received: Int): ApiError("STOCK_LIMIT_EXCEEDED")

    /** It has already been replayed or dismissed */
    data object DeadLetterClosed: ApiError("DEAD_LETTER_CLOSED")

    /** Someone else replayed or dismissed it at the same moment */
    data object DeadLetterChanged: ApiError("DEAD_LETTER_CHANGED")

    /** [earlierId] is waiting with the same key, so it has to be dealt with first */
    data class EarlierDeadLetterWaiting(val earlierId: Uuid): ApiError("EARLIER_DEAD_LETTER_WAITING")

    /** Replaying it failed, for [reason], in the words of whatever failed, so it's still waiting */
    data class ReplayFailed(val reason: String): ApiError("REPLAY_FAILED")

    data class InvalidDismissal(val problems: List<FieldProblem>): ApiError("INVALID_DISMISSAL")

    /** What was typed to find products can't be a query, such as one that's too long */
    data class InvalidQuery(val problems: List<FieldProblem>): ApiError("INVALID_QUERY")

    data class Shortage(
        val productId: Uuid,
        val name: String,
        val available: Int
    )
}
