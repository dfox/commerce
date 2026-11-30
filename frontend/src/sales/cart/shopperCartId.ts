const CART_ID_KEY = "cartId";

// The shopper's cart, kept in memory as well, since storage can be unavailable, for example in a
// private window. Then the cart lasts only as long as the page.
let shopperCartId: string | null = storedCartId();

function storedCartId(): string | null {
  try {
    return localStorage.getItem(CART_ID_KEY);
  } catch {
    return null;
  }
}

/** The shopper's cart's ID, or null if they have none yet */
export function savedCartId(): string | null {
  return shopperCartId;
}

export function saveCartId(id: string) {
  shopperCartId = id;
  try {
    localStorage.setItem(CART_ID_KEY, id);
  } catch {
    // The cart just won't outlast this page
  }
}
