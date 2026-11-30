import { useEffect, useState } from "react";
import i18n from "../../i18n";
import type { Cart } from "./types";
import type { Checkout } from "../checkout/types";
import { fetchCartAndCheckout } from "../checkout/checkoutApi";

export type CartState =
  | { status: "loading" }
  | { status: "error"; message: string }
  | { status: "loaded"; cart: Cart };

export type ShopperCart = {
  state: CartState;
  // The cart's active checkout, or null if it has none or hasn't loaded
  checkout: Checkout | null;
  /** Reads the cart and its checkout again, and gives the checkout, or rejects if that fails */
  reload: () => Promise<Checkout | null>;
};

/**
 * The shopper's cart and its checkout, which every page of the shop reads, read again when the
 * language changes, since the products' names are in it. A cart that can't be read is passed to
 * `onError` as well as kept in the state.
 */
export function useShopperCart(onError: (message: string) => void): ShopperCart {
  const [state, setState] = useState<CartState>({ status: "loading" });
  const [checkout, setCheckout] = useState<Checkout | null>(null);

  useEffect(() => {
    const controller = new AbortController();

    fetchCartAndCheckout(controller.signal)
      .then(([cart, loaded]) => {
        setState({ status: "loaded", cart });
        setCheckout(loaded);
      })
      .catch((error: Error) => {
        if (!controller.signal.aborted) {
          setState({ status: "error", message: error.message });
          onError(error.message);
        }
      });

    return () => controller.abort();
  }, [i18n.language]);

  async function reload(): Promise<Checkout | null> {
    const [cart, loaded] = await fetchCartAndCheckout();
    setState({ status: "loaded", cart });
    setCheckout(loaded);
    return loaded;
  }

  return { state, checkout, reload };
}
