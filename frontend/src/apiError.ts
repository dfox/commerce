import i18n from "./i18n";

type Shortage = {
  productId: string;
  name: string;
  available: number;
};

export type ProductProblem =
  | "INVALID_SKU"
  | "INVALID_NAME"
  | "INVALID_DESCRIPTION"
  | "INVALID_PRICE"
  | "INVALID_LANGUAGE";

// Matches ApiError.kt on the server
type ApiError =
  | { code: "INVALID_PRODUCT"; problems: ProductProblem[] }
  | { code: "DUPLICATE_SKU"; sku: string }
  | { code: "PRODUCT_CHANGED" }
  | { code: "STOCK_LIMIT_EXCEEDED"; onHand: number; received: number }
  | { code: "INVALID_QUANTITY"; quantity: number }
  | { code: "QUANTITY_LIMIT_EXCEEDED"; existingQuantity: number; requestedQuantity: number }
  | { code: "INSUFFICIENT_STOCK"; shortages: Shortage[] }
  | { code: "CART_CHANGED" }
  | { code: "CART_EMPTY" }
  | { code: "CHECKOUT_IN_PROGRESS" }
  | { code: "CHECKOUT_COMPLETED" }
  | { code: "CHECKOUT_CANCELLED" }
  | { code: "CHECKOUT_EXPIRED" };

function shortageMessage({ name, available }: Shortage): string {
  return available === 0
    ? i18n.t("errors.itemOutOfStock", { name })
    : i18n.t("errors.itemLowStock", { name, count: available });
}

function problemMessage(problem: ProductProblem): string {
  switch (problem) {
    case "INVALID_SKU":
      return i18n.t("errors.invalidSku");
    case "INVALID_NAME":
      return i18n.t("errors.invalidName");
    case "INVALID_DESCRIPTION":
      return i18n.t("errors.invalidDescription");
    case "INVALID_PRICE":
      return i18n.t("errors.invalidPrice");
    case "INVALID_LANGUAGE":
      return i18n.t("errors.invalidLanguage");
  }
}

/** Keeps the problems as well as the message, so that a form can mark the fields they're about */
export class InvalidProductError extends Error {
  problems: ProductProblem[];

  constructor(problems: ProductProblem[]) {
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
    case "CHECKOUT_COMPLETED":
      return i18n.t("errors.checkoutCompleted");
    case "CHECKOUT_CANCELLED":
      return i18n.t("errors.checkoutCancelled");
    case "CHECKOUT_EXPIRED":
      return i18n.t("errors.checkoutExpired");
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
