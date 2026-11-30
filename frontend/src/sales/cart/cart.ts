import { responseError } from "../../apiError";
import i18n, { apiFetch } from "../../i18n";
import type { Money } from "../../money";
import type { ProductChange } from "../../catalog/product/productChange";
import type { Photo } from "../../catalog/photo/photo";

const CART_ID_KEY = "cartId";

// The shopper's cart, kept in memory as well, since storage can be unavailable, for example in a
// private window. Then the cart lasts only as long as the page.
let shopperCartId: string | null = savedCartId();

function savedCartId(): string | null {
  try {
    return localStorage.getItem(CART_ID_KEY);
  } catch {
    return null;
  }
}

function saveCartId(id: string) {
  shopperCartId = id;
  try {
    localStorage.setItem(CART_ID_KEY, id);
  } catch {
    // The cart just won't outlast this page
  }
}

export type CartItem = {
  productId: string;
  // The product's current version, sent back to acknowledge the changes shown with it
  productVersion: number;
  sku: string;
  name: string;
  description: string;
  quantity: number;
  unitPrice: Money;
  lineTotal: Money;
  updatedAt: string;
  // What's different about the product since it was added or last acknowledged
  changes: ProductChange[];
  photos: Photo[];
};

export type Cart = {
  id: string;
  items: CartItem[];
  total: Money;
};

/**
 * The shopper's cart. A shopper who has none yet, or whose cart is gone because it was left long
 * enough to expire, gets a new one.
 */
export async function fetchCart(signal?: AbortSignal): Promise<Cart> {
  if (shopperCartId !== null) {
    const response = await apiFetch(`/cart/${shopperCartId}`, { signal });
    if (response.ok) {
      return response.json();
    }
    if (response.status !== 404) {
      throw await responseError(response, i18n.t("errors.loadCart"));
    }
  }
  const cart = await createCart(signal);
  saveCartId(cart.id);
  return cart;
}

async function createCart(signal?: AbortSignal): Promise<Cart> {
  const response = await apiFetch("/carts", { method: "POST", signal });
  if (!response.ok) {
    throw await responseError(response, i18n.t("errors.createCart"));
  }
  return response.json();
}

/** Adds `quantity` of the product, one unless it says more, to what the cart holds of it already */
export async function addCartItem(id: string, productId: string, quantity = 1): Promise<void> {
  const response = await apiFetch(`/cart/${id}/items`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ productId, quantity }),
  });
  if (!response.ok) {
    throw await responseError(response, i18n.t("errors.addItem"));
  }
}

export async function setCartItemQuantity(
  id: string,
  productId: string,
  quantity: number,
): Promise<void> {
  const response = await apiFetch(`/cart/${id}/items/${productId}`, {
    method: "PATCH",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ quantity }),
  });
  if (!response.ok) {
    throw await responseError(response, i18n.t("errors.updateQuantity"));
  }
}

export async function removeCartItem(id: string, productId: string): Promise<void> {
  const response = await apiFetch(`/cart/${id}/items/${productId}`, {
    method: "DELETE",
  });
  if (!response.ok) {
    throw await responseError(response, i18n.t("errors.removeItem"));
  }
}

// Sends the version that was shown, so a change made since then is still shown afterwards
export async function acknowledgeCartItemChanges(id: string, item: CartItem): Promise<void> {
  const response = await apiFetch(`/cart/${id}/items/${item.productId}/acknowledge`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ productVersion: item.productVersion }),
  });
  if (!response.ok) {
    throw await responseError(response, i18n.t("errors.acknowledgeChanges"));
  }
}
