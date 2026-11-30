import type { CartItem } from "../cart/types";
import type { Checkout } from "./types";

/** During a checkout, shows the prices it fixed so that the rows add up to its total */
export function withCheckoutPrices(items: CartItem[], checkout: Checkout | null): CartItem[] {
  return items.map((item) => {
    const line = checkout?.items.find(({ productId }) => productId === item.productId);
    return line ? { ...item, unitPrice: line.unitPrice, lineTotal: line.lineTotal } : item;
  });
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

