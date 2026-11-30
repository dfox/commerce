/**
 * The amount is a decimal string in the currency's main unit, such as "19.99" for dollars. It's a
 * string because a number can't hold every amount exactly.
 */
export type Money = {
  amount: string;
  currency: string;
};

/**
 * Matches Page.kt on the server: part of a long list. `next` is passed back as `after` to get the
 * page that follows, and is null on the last page. It's opaque, so it's never read or built here.
 */
export type Page<T> = { items: T[]; next: string | null };

export type Shortage = {
  productId: string;
  name: string;
  available: number;
};

/**
 * Matches FieldProblem.kt on the server, which FrontendMirrorTest checks. The field is a path such
 * as "translations.es.name".
 */
export type ServerFieldProblem = { field: string } & (
  | { error: "REQUIRED" }
  | { error: "MAX_LENGTH_EXCEEDED"; expected: number; actual: number }
  | { error: "PATTERN_MISMATCH" }
  | { error: "NEGATIVE"; actual: string }
  | { error: "MAX_DECIMAL_PLACES_EXCEEDED"; expected: number; actual: number }
  | { error: "MAX_WHOLE_DIGITS_EXCEEDED"; expected: number; actual: number }
  | { error: "MISSING_KEY"; expected: string }
  | { error: "DUPLICATE_KEY"; actual: string }
  | { error: "NO_LANGUAGE"; actual: string }
  | { error: "MALFORMED_LANGUAGE_TAG"; tag: string }
  | { error: "INVALID_UUID"; actual: string }
);

// NOT_AN_AMOUNT comes from the form instead, when it can't read the price that was typed
export type FieldProblem = ServerFieldProblem | { field: string; error: "NOT_AN_AMOUNT" };

// Matches DeclineReason in PaymentProcessor.kt on the server
export type DeclineReason = "CARD_DECLINED" | "INSUFFICIENT_FUNDS" | "EXPIRED_CARD" | "PROCESSING_ERROR";

// Matches ApiError.kt on the server, which FrontendMirrorTest checks
export type ApiError =
  | { code: "INVALID_PRODUCT"; problems: ServerFieldProblem[] }
  | { code: "DUPLICATE_SKU"; sku: string }
  | { code: "PRODUCT_CHANGED" }
  | { code: "INVALID_ATTRIBUTE"; problems: ServerFieldProblem[] }
  | { code: "ATTRIBUTE_CHANGED" }
  | { code: "ATTRIBUTES_NOT_FOUND"; attributeIds: string[] }
  | { code: "UNSUPPORTED_PHOTO_TYPE" }
  | { code: "PHOTO_TOO_LARGE"; maxSize: number }
  | { code: "PHOTOS_NOT_FOUND"; photoIds: string[] }
  | { code: "PHOTO_ALREADY_ADDED" }
  | { code: "PHOTO_LIMIT_REACHED"; maxPhotos: number }
  | { code: "PHOTO_NOT_ON_PRODUCT" }
  | { code: "INVALID_PHOTO_ORDER" }
  | { code: "PRODUCT_NOT_FOUND"; productId: string }
  | { code: "SHOWCASE_CHANGED" }
  | { code: "PRODUCT_ALREADY_SHOWN" }
  | { code: "SHOWCASE_FULL"; maxProducts: number }
  | { code: "PRODUCT_NOT_SHOWN" }
  | { code: "INVALID_SHOWCASE_ORDER" }
  | { code: "INVALID_FAMILY"; problems: ServerFieldProblem[] }
  | { code: "FAMILY_CHANGED" }
  | { code: "INVALID_FAMILY_ATTRIBUTES"; maxAttributes: number }
  | { code: "FAMILY_FULL"; maxProducts: number }
  | { code: "DUPLICATE_VARIANT"; productId: string }
  | { code: "VARIANT_VALUES_MISSING"; attributeIds: string[] }
  | { code: "PRODUCT_ALREADY_IN_FAMILY" }
  | { code: "PRODUCT_IN_ANOTHER_FAMILY" }
  | { code: "SKU_NOT_FOUND"; sku: string }
  | { code: "ORDER_CHANGED" }
  | { code: "NOTHING_TO_RETURN" }
  | { code: "RETURN_REQUEST_REUSED" }
  | { code: "RETURN_EXCEEDS_PURCHASE"; productId: string; returnable: number }
  | { code: "STOCK_LIMIT_EXCEEDED"; onHand: number; received: number }
  | { code: "INVALID_QUANTITY"; quantity: number }
  | { code: "QUANTITY_LIMIT_EXCEEDED"; existingQuantity: number; requestedQuantity: number }
  | { code: "INSUFFICIENT_STOCK"; shortages: Shortage[] }
  | { code: "CART_CHANGED" }
  | { code: "CART_EMPTY" }
  | { code: "CHECKOUT_IN_PROGRESS" }
  | { code: "CHANGES_ALREADY_ACKNOWLEDGED" }
  | { code: "INVALID_PRODUCT_VERSION" }
  | { code: "CHECKOUT_COMPLETED" }
  | { code: "CHECKOUT_CANCELLED" }
  | { code: "CHECKOUT_EXPIRED" }
  | { code: "PAYMENT_DECLINED"; reason: DeclineReason }
  | { code: "INVALID_PAYMENT_METHOD" }
  | { code: "PAYMENT_UNAVAILABLE" }
  | { code: "PRODUCTS_NOT_FOUND"; productIds: string[] }
  | { code: "DEAD_LETTER_CLOSED" }
  | { code: "DEAD_LETTER_CHANGED" }
  | { code: "EARLIER_DEAD_LETTER_WAITING"; earlierId: string }
  | { code: "REPLAY_FAILED"; reason: string }
  | { code: "INVALID_DISMISSAL"; problems: ServerFieldProblem[] }
  | { code: "INVALID_QUERY"; problems: ServerFieldProblem[] };

// How a stream from the server is, such as the event log's
export type ConnectionStatus = "connecting" | "connected" | "disconnected";
