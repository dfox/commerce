import { httpError, responseError } from "../../apiError";
import i18n, { apiFetch } from "../../i18n";
import { fetchCart } from "../cart/cartApi";
import type { Cart } from "../cart/types";
import type { Checkout } from "./types";

/** The cart's active checkout, or null if it doesn't have one, or there's no cart */
export async function fetchCheckout(signal?: AbortSignal): Promise<Checkout | null> {
  const response = await apiFetch("/cart/checkout", { signal });
  if (response.status === 204 || response.status === 404) {
    return null;
  }
  if (!response.ok) {
    throw httpError(i18n.t("errors.loadCheckout"), response);
  }
  return response.json();
}

/** The shopper's cart and its checkout, read together, since the page shows both */
export async function fetchCartAndCheckout(signal?: AbortSignal): Promise<[Cart, Checkout | null]> {
  return Promise.all([fetchCart(signal), fetchCheckout(signal)]);
}

export async function startCheckout(): Promise<void> {
  const response = await apiFetch("/cart/checkout", { method: "POST" });
  if (!response.ok) {
    throw await responseError(response, i18n.t("errors.startCheckout"));
  }
}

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
