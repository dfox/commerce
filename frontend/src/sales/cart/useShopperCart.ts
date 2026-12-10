import { useEffect, useReducer, useRef } from "react";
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
  // Numbers each read as it begins, so a slow one can't arrive after a newer one and put back what it read
  const reads = useRef(0);

  async function reload(signal?: AbortSignal): Promise<Checkout | null> {
    reads.current += 1;
    const read = reads.current;
    const [cart, checkout] = await fetchCartAndCheckout(signal);
    if (read === reads.current) {
      dispatch({ type: "CartLoaded", cart, checkout });
    }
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

  // The cart's controls are only enabled once it has loaded. The server finds the cart from the
  // session, so the page needn't say which.
  async function runOnCart(action: () => Promise<void>): Promise<boolean> {
    if (state.cart.status !== "loaded") {
      return false;
    }
    return run(action);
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
    addItem: (productId, quantity = 1) => runOnCart(() => addCartItem(productId, quantity)),
    setQuantity: (productId, quantity) => runOnCart(() => setCartItemQuantity(productId, quantity)),
    removeItem: (productId) => runOnCart(() => removeCartItem(productId)),
    acknowledgeChanges: (item) => runOnCart(() => acknowledgeCartItemChanges(item)),
    startCheckout: () => runOnCart(startCheckout),
    completeCheckout: (paymentMethod) => runOnCheckout((id) => completeCheckout(id, paymentMethod)),
    cancelCheckout: () => runOnCheckout(cancelCheckout),
  };
}
