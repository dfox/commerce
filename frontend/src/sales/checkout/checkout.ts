import { httpError, responseError } from "../../apiError";
import { fetchCart, type Cart, type CartItem } from "../cart/cart";
import i18n, { apiFetch } from "../../i18n";
import type { Money } from "../../money";

export type Checkout = {
  id: string;
  cartId: string;
  status: string;
  expiresAt: string;
  items: { productId: string; unitPrice: Money; lineTotal: Money }[];
  total: Money;
};

/** During a checkout, shows the prices it fixed so that the rows add up to its total */
export function withCheckoutPrices(items: CartItem[], checkout: Checkout | null): CartItem[] {
  return items.map((item) => {
    const line = checkout?.items.find(({ productId }) => productId === item.productId);
    return line ? { ...item, unitPrice: line.unitPrice, lineTotal: line.lineTotal } : item;
  });
}

/** The cart's active checkout, or null if it doesn't have one */
export async function fetchCheckout(cartId: string, signal?: AbortSignal): Promise<Checkout | null> {
  const response = await apiFetch(`/cart/${cartId}/checkout`, { signal });
  if (response.status === 204) {
    return null;
  }
  if (!response.ok) {
    throw httpError(i18n.t("errors.loadCheckout"), response);
  }
  return response.json();
}

/** The checkout is found from the cart, which may be a new one, so the cart comes first */
export async function fetchCartAndCheckout(signal?: AbortSignal): Promise<[Cart, Checkout | null]> {
  const cart = await fetchCart(signal);
  return [cart, await fetchCheckout(cart.id, signal)];
}

export async function startCheckout(cartId: string): Promise<void> {
  const response = await apiFetch(`/cart/${cartId}/checkout`, { method: "POST" });
  if (!response.ok) {
    throw await responseError(response, i18n.t("errors.startCheckout"));
  }
}

// The fake processor's test cards, named after Stripe's test payment methods. A real shop would get
// a token from the vendor's own form instead, so that card details never reach the server.
export const TEST_CARDS = [
  { token: "pm_card_visa", label: "checkout.cards.succeeds" },
  { token: "pm_card_chargeDeclined", label: "checkout.cards.declined" },
  { token: "pm_card_chargeDeclinedInsufficientFunds", label: "checkout.cards.insufficientFunds" },
  { token: "pm_card_chargeDeclinedExpiredCard", label: "checkout.cards.expiredCard" },
  { token: "pm_card_chargeDeclinedProcessingError", label: "checkout.cards.processingError" },
  { token: "pm_card_refundFail", label: "checkout.cards.refundFails" },
] as const;

// How often the server is asked again once the timer has run out, since its clock decides, and
// can be behind this one
export const EXPIRY_RECHECK_MS = 5000;

export async function completeCheckout(id: string, paymentMethod: string): Promise<void> {
  const response = await apiFetch(`/checkout/${id}/complete`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ paymentMethod }),
  });
  if (!response.ok) {
    throw await responseError(response, i18n.t("errors.placeOrder"));
  }
}

export async function cancelCheckout(id: string): Promise<void> {
  const response = await apiFetch(`/checkout/${id}/cancel`, { method: "POST" });
  if (!response.ok) {
    throw await responseError(response, i18n.t("errors.cancelCheckout"));
  }
}
