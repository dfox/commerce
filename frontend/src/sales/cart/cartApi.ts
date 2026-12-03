import { responseError } from "../../apiError";
import i18n, { apiFetch } from "../../i18n";
import type { Cart, CartItem } from "./types";

/**
 * What a visitor who hasn't added anything yet sees. They have no cart, and no session, until their
 * first item makes one.
 */
export const NO_CART: Cart = { id: "", items: [], total: { amount: "0.00", currency: "USD" } };

/**
 * The shopper's cart, which the server finds from their session. A visitor who has none yet, or
 * whose cart is gone because it was left long enough to expire, has an empty one.
 */
export async function fetchCart(signal?: AbortSignal): Promise<Cart> {
  const response = await apiFetch("/cart", { signal });
  if (response.status === 404) {
    return NO_CART;
  }
  if (!response.ok) {
    throw await responseError(response, i18n.t("errors.loadCart"));
  }
  return response.json();
}

async function createCart(): Promise<void> {
  const response = await apiFetch("/cart", { method: "POST" });
  if (!response.ok) {
    throw await responseError(response, i18n.t("errors.createCart"));
  }
}

/**
 * Adds `quantity` of the product, one unless it says more, to what the cart holds of it already. A
 * visitor's first item makes their cart, and with it the session that finds it again.
 */
export async function addCartItem(productId: string, quantity = 1): Promise<void> {
  const add = () =>
    apiFetch("/cart/items", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ productId, quantity }),
    });
  let response = await add();
  if (response.status === 404) {
    // Most likely no cart yet. An unknown product is refused again, since making a cart gives back
    // the one there is.
    await createCart();
    response = await add();
  }
  if (!response.ok) {
    throw await responseError(response, i18n.t("errors.addItem"));
  }
}

export async function setCartItemQuantity(productId: string, quantity: number): Promise<void> {
  const response = await apiFetch(`/cart/items/${productId}`, {
    method: "PATCH",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ quantity }),
  });
  if (!response.ok) {
    throw await responseError(response, i18n.t("errors.updateQuantity"));
  }
}

export async function removeCartItem(productId: string): Promise<void> {
  const response = await apiFetch(`/cart/items/${productId}`, {
    method: "DELETE",
  });
  if (!response.ok) {
    throw await responseError(response, i18n.t("errors.removeItem"));
  }
}

// Sends the version that was shown, so a change made since then is still shown afterwards
export async function acknowledgeCartItemChanges(item: CartItem): Promise<void> {
  const response = await apiFetch(`/cart/items/${item.productId}/acknowledge`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ productVersion: item.productVersion }),
  });
  if (!response.ok) {
    throw await responseError(response, i18n.t("errors.acknowledgeChanges"));
  }
}
