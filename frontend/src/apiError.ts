import i18n, { LANGUAGES } from "./i18n";
import type { ApiError, DeclineReason, FieldProblem, Shortage } from "./types";

function declineMessage(reason: DeclineReason): string {
  switch (reason) {
    case "CARD_DECLINED":
      return i18n.t("errors.cardDeclined");
    case "INSUFFICIENT_FUNDS":
      return i18n.t("errors.insufficientFunds");
    case "EXPIRED_CARD":
      return i18n.t("errors.expiredCard");
    case "PROCESSING_ERROR":
      return i18n.t("errors.processingError");
  }
}

function shortageMessage({ name, available }: Shortage): string {
  return available === 0
    ? i18n.t("errors.itemOutOfStock", { name })
    : i18n.t("errors.itemLowStock", { name, count: available });
}

function languageName(tag: string): string {
  return LANGUAGES.find(({ code }) => code === tag)?.name ?? tag;
}

/** What the form calls the field, such as "Name (Español)" for "translations.es.name" */
function fieldLabel(field: string): string {
  const [first, language, part] = field.split(".");
  if (first === "translations" && part === "name") {
    return i18n.t("admin.nameIn", { language: languageName(language) });
  }
  if (first === "translations" && part === "description") {
    return i18n.t("admin.descriptionIn", { language: languageName(language) });
  }
  if (first === "names") {
    return i18n.t("admin.attributeNameIn", { language: languageName(language) });
  }
  if (first === "attributes") {
    return i18n.t("admin.attributeValue");
  }
  if (first === "sku") {
    return i18n.t("products.sku");
  }
  if (first === "price") {
    return i18n.t("products.price");
  }
  if (first === "reason") {
    return i18n.t("admin.dismissalReason");
  }
  if (first === "q") {
    return i18n.t("products.search");
  }
  return field;
}

function problemMessage(problem: FieldProblem): string {
  const field = fieldLabel(problem.field);
  switch (problem.error) {
    case "REQUIRED":
      return i18n.t("errors.required", { field });
    case "MAX_LENGTH_EXCEEDED":
      return i18n.t("errors.maxLengthExceeded", { field, expected: problem.expected, actual: problem.actual });
    case "PATTERN_MISMATCH":
      // The SKU's is the only pattern, so it can say what's wrong
      return problem.field === "sku" ? i18n.t("errors.skuPattern") : i18n.t("errors.patternMismatch", { field });
    case "NEGATIVE":
      return i18n.t("errors.negative", { field });
    case "MAX_DECIMAL_PLACES_EXCEEDED":
      return i18n.t("errors.maxDecimalPlacesExceeded", { field, count: problem.expected });
    case "MAX_WHOLE_DIGITS_EXCEEDED":
      return i18n.t("errors.maxWholeDigitsExceeded", { field, count: problem.expected });
    case "MISSING_KEY":
      return i18n.t("errors.missingTranslation", { language: languageName(problem.expected) });
    case "DUPLICATE_KEY":
      // The tag as it was sent, which is what tells the two apart
      return i18n.t("errors.duplicateLanguage", { tag: problem.field.slice("translations.".length) });
    case "NO_LANGUAGE":
      return i18n.t("errors.invalidLanguage", { tag: problem.actual });
    case "MALFORMED_LANGUAGE_TAG":
      return i18n.t("errors.invalidLanguage", { tag: problem.tag });
    case "INVALID_UUID":
      return i18n.t("errors.invalidId", { field, actual: problem.actual });
    case "NOT_AN_AMOUNT":
      return i18n.t("errors.notAnAmount", { field });
  }
}

/** Keeps the problems as well as the message, so that a form can mark the fields they're about */
export class InvalidProductError extends Error {
  problems: FieldProblem[];

  constructor(problems: FieldProblem[]) {
    super(problems.map(problemMessage).join(i18n.t("errors.shortageSeparator")));
    this.problems = problems;
  }
}

function apiErrorMessage(error: Exclude<ApiError, { code: "INVALID_PRODUCT" }>): string {
  switch (error.code) {
    case "DUPLICATE_SKU":
      return i18n.t("errors.duplicateSku", { sku: error.sku });
    case "PRODUCT_CHANGED":
      return i18n.t("errors.productChanged");
    case "ATTRIBUTE_CHANGED":
      return i18n.t("errors.attributeChanged");
    case "ATTRIBUTES_NOT_FOUND":
      return i18n.t("errors.attributesNotFound", { count: error.attributeIds.length });
    case "UNSUPPORTED_PHOTO_TYPE":
      return i18n.t("errors.unsupportedPhotoType");
    case "PHOTO_TOO_LARGE":
      return i18n.t("errors.photoTooLarge", { megabytes: Math.floor(error.maxSize / (1024 * 1024)) });
    case "PHOTOS_NOT_FOUND":
      return i18n.t("errors.photosNotFound", { count: error.photoIds.length });
    case "PHOTO_ALREADY_ADDED":
      return i18n.t("errors.photoAlreadyAdded");
    case "PHOTO_LIMIT_REACHED":
      return i18n.t("errors.photoLimitReached", { maxPhotos: error.maxPhotos });
    case "PHOTO_NOT_ON_PRODUCT":
      return i18n.t("errors.photoNotOnProduct");
    case "INVALID_PHOTO_ORDER":
      return i18n.t("errors.invalidPhotoOrder");
    case "PRODUCT_NOT_FOUND":
      return i18n.t("errors.productNotFound");
    case "SHOWCASE_CHANGED":
      return i18n.t("errors.showcaseChanged");
    case "PRODUCT_ALREADY_SHOWN":
      return i18n.t("errors.productAlreadyShown");
    case "SHOWCASE_FULL":
      return i18n.t("errors.showcaseFull", { maxProducts: error.maxProducts });
    case "PRODUCT_NOT_SHOWN":
      return i18n.t("errors.productNotShown");
    case "INVALID_SHOWCASE_ORDER":
      return i18n.t("errors.invalidShowcaseOrder");
    case "FAMILY_CHANGED":
      return i18n.t("errors.familyChanged");
    case "INVALID_FAMILY_ATTRIBUTES":
      return i18n.t("errors.invalidFamilyAttributes", { maxAttributes: error.maxAttributes });
    case "FAMILY_FULL":
      return i18n.t("errors.familyFull", { maxProducts: error.maxProducts });
    case "DUPLICATE_VARIANT":
      return i18n.t("errors.duplicateVariant");
    case "VARIANT_VALUES_MISSING":
      return i18n.t("errors.variantValuesMissing");
    case "PRODUCT_ALREADY_IN_FAMILY":
      return i18n.t("errors.productAlreadyInFamily");
    case "PRODUCT_IN_ANOTHER_FAMILY":
      return i18n.t("errors.productInAnotherFamily");
    case "SKU_NOT_FOUND":
      return i18n.t("errors.skuNotFound", { sku: error.sku });
    case "ORDER_CHANGED":
      return i18n.t("errors.orderChanged");
    case "NOTHING_TO_RETURN":
      return i18n.t("errors.nothingToReturn");
    case "RETURN_REQUEST_REUSED":
      return i18n.t("errors.returnRequestReused");
    case "RETURN_EXCEEDS_PURCHASE":
      return i18n.t("errors.returnExceedsPurchase", { count: error.returnable });
    case "STOCK_LIMIT_EXCEEDED":
      return i18n.t("errors.stockLimitExceeded", { onHand: error.onHand, received: error.received });
    case "INVALID_QUANTITY":
      return i18n.t("errors.invalidQuantity", { quantity: error.quantity });
    case "QUANTITY_LIMIT_EXCEEDED":
      return i18n.t("errors.quantityLimitExceeded", {
        existingQuantity: error.existingQuantity,
        requestedQuantity: error.requestedQuantity,
      });
    case "INSUFFICIENT_STOCK":
      return error.shortages.map(shortageMessage).join(i18n.t("errors.shortageSeparator"));
    case "CART_CHANGED":
      return i18n.t("errors.cartChanged");
    case "CART_EMPTY":
      return i18n.t("errors.cartEmpty");
    case "CHECKOUT_IN_PROGRESS":
      return i18n.t("errors.checkoutInProgress");
    case "CHANGES_ALREADY_ACKNOWLEDGED":
      return i18n.t("errors.changesAlreadyAcknowledged");
    case "INVALID_PRODUCT_VERSION":
      return i18n.t("errors.invalidProductVersion");
    case "CHECKOUT_COMPLETED":
      return i18n.t("errors.checkoutCompleted");
    case "CHECKOUT_CANCELLED":
      return i18n.t("errors.checkoutCancelled");
    case "CHECKOUT_EXPIRED":
      return i18n.t("errors.checkoutExpired");
    case "PAYMENT_DECLINED":
      return declineMessage(error.reason);
    case "INVALID_PAYMENT_METHOD":
      return i18n.t("errors.invalidPaymentMethod");
    case "PAYMENT_UNAVAILABLE":
      return i18n.t("errors.paymentUnavailable");
    case "PRODUCTS_NOT_FOUND":
      return i18n.t("errors.productsNotFound", { count: error.productIds.length });
    case "DEAD_LETTER_CLOSED":
      return i18n.t("errors.deadLetterClosed");
    case "DEAD_LETTER_CHANGED":
      return i18n.t("errors.deadLetterChanged");
    case "EARLIER_DEAD_LETTER_WAITING":
      return i18n.t("errors.earlierDeadLetterWaiting", { id: error.earlierId.slice(0, 8) });
    // The reason is the server's own words, such as a handler's error, so it's shown as it is
    case "REPLAY_FAILED":
      return i18n.t("errors.replayFailed", { reason: error.reason });
    case "INVALID_ATTRIBUTE":
    case "INVALID_FAMILY":
    case "INVALID_DISMISSAL":
    case "INVALID_QUERY":
      return error.problems.map(problemMessage).join(i18n.t("errors.shortageSeparator"));
  }
}

/** For a failure the server doesn't explain */
export function httpError(message: string, response: Response): Error {
  return new Error(i18n.t("errors.withStatus", { message, status: response.status }));
}

// The server explains most failures with an ApiError in the response body, and the fallback
// covers the rest
export async function responseError(response: Response, fallback: string): Promise<Error> {
  if (response.headers.get("Content-Type")?.startsWith("application/json")) {
    const error: ApiError = await response.json();
    return error.code === "INVALID_PRODUCT"
      ? new InvalidProductError(error.problems)
      : new Error(apiErrorMessage(error));
  }
  return httpError(fallback, response);
}
