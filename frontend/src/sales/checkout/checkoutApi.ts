import { httpError, responseError } from "../../apiError";
import i18n, { apiFetch } from "../../i18n";
import { fetchCart } from "../cart/cartApi";
import type { Cart } from "../cart/types";
import type { Checkout } from "./types";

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
