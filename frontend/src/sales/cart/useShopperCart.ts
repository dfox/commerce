import { useEffect, useReducer } from "react";
import i18n from "../../i18n";
import { acknowledgeCartItemChanges, addCartItem, removeCartItem, setCartItemQuantity } from "./cartApi";
import { applyEvent, canChangeCart, initialShopperCart, type ShopperCartState } from "./cartState";
import type { CartItem } from "./types";
import type { Checkout } from "../checkout/types";
import { cancelCheckout, completeCheckout, fetchCartAndCheckout, startCheckout } from "../checkout/checkoutApi";

/**
 * The shopper's cart, and the commands that change it. Each command resolves to whether it worked
 * and the page was brought up to date after it.
 */
export type ShopperCart = ShopperCartState & {
  canChange: boolean;
  /** Reads the cart and its checkout again, and gives the checkout, or rejects if that fails */
  reload: () => Promise<Checkout | null>;
  // Adds one, unless it says more
  addItem: (productId: string, quantity?: number) => Promise<boolean>;
  setQuantity: (productId: string, quantity: number) => Promise<boolean>;
  removeItem: (productId: string) => Promise<boolean>;
  acknowledgeChanges: (item: CartItem) => Promise<boolean>;
  startCheckout: () => Promise<boolean>;
  completeCheckout: (paymentMethod: string) => Promise<boolean>;
  cancelCheckout: () => Promise<boolean>;
};

/**
 * The shopper's cart and its checkout, which every page of the shop reads, read again when the
 * language changes, since the products' names are in it. A cart that can't be read is passed to
 * `onError` as well as kept in the state, and so is a command that fails. After each command, the
 * cart is read again with whatever else the page shows, which `alsoReload` reads.
 */
export function useShopperCart(onError: (message: string) => void, alsoReload: () => Promise<void> = async () => {}): ShopperCart {
  const [state, dispatch] = useReducer(applyEvent, initialShopperCart);

  async function reload(signal?: AbortSignal): Promise<Checkout | null> {
    const [cart, checkout] = await fetchCartAndCheckout(signal);
    dispatch({ type: "CartLoaded", cart, checkout });
    return checkout;
  }

  useEffect(() => {
    const controller = new AbortController();

    reload(controller.signal).catch((error: Error) => {
      if (!controller.signal.aborted) {
        dispatch({ type: "CartLoadFailed", message: error.message });
        onError(error.message);
      }
    });

    return () => controller.abort();
  }, [i18n.language]);

  // Reloads whether or not the action worked, because a failure usually means that the page
  // was out of date. For example, the checkout may have expired or stock may have run out.
  async function run(action: () => Promise<void>): Promise<boolean> {
    dispatch({ type: "ActionStarted" });
    let worked = true;

    try {
      await action();
    } catch (error) {
      worked = false;
      onError((error as Error).message);
    }

    try {
      await Promise.all([reload(), alsoReload()]);
    } catch (error) {
      worked = false;
      onError((error as Error).message);
    } finally {
      dispatch({ type: "ActionEnded" });
    }
    return worked;
  }

  // The cart's controls are only enabled once it has loaded, so there's always a cart to change
  async function runOnCart(action: (cartId: string) => Promise<void>): Promise<boolean> {
    if (state.cart.status !== "loaded") {
      return false;
    }
    const id = state.cart.cart.id;
    return run(() => action(id));
  }

  // The checkout's controls only show while there's one
  async function runOnCheckout(action: (checkoutId: string) => Promise<void>): Promise<boolean> {
    if (state.checkout === null) {
      return false;
    }
    const id = state.checkout.id;
    return run(() => action(id));
  }

  return {
    ...state,
    canChange: canChangeCart(state),
    reload: () => reload(),
    addItem: (productId, quantity = 1) => runOnCart((id) => addCartItem(id, productId, quantity)),
    setQuantity: (productId, quantity) => runOnCart((id) => setCartItemQuantity(id, productId, quantity)),
    removeItem: (productId) => runOnCart((id) => removeCartItem(id, productId)),
    acknowledgeChanges: (item) => runOnCart((id) => acknowledgeCartItemChanges(id, item)),
    startCheckout: () => runOnCart(startCheckout),
    completeCheckout: (paymentMethod) => runOnCheckout((id) => completeCheckout(id, paymentMethod)),
    cancelCheckout: () => runOnCheckout(cancelCheckout),
  };
}
