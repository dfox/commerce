import type { Cart } from "./types";
import type { Checkout } from "../checkout/types";

export type CartState =
  | { status: "loading" }
  | { status: "error"; message: string }
  | { status: "loaded"; cart: Cart };

/** The shopper's cart and its checkout, as the server last sent them, and whether an action is running */
export type ShopperCartState = {
  cart: CartState;
  // The cart's active checkout, or null if it has none or hasn't loaded
  checkout: Checkout | null;
  updating: boolean;
};

/** What happened to the shopper's cart, as the page saw it */
export type ShopperCartEvent =
  | { type: "CartLoaded"; cart: Cart; checkout: Checkout | null }
  | { type: "CartLoadFailed"; message: string }
  | { type: "ActionStarted" }
  | { type: "ActionEnded" };

export const initialShopperCart: ShopperCartState = { cart: { status: "loading" }, checkout: null, updating: false };

/**
 * The state after `event`. It only keeps what the server sent, and never works out what an action
 * will have done, since the cart is read again after every one.
 */
export function applyEvent(state: ShopperCartState, event: ShopperCartEvent): ShopperCartState {
  switch (event.type) {
    case "CartLoaded":
      return { ...state, cart: { status: "loaded", cart: event.cart }, checkout: event.checkout };
    case "CartLoadFailed":
      return { ...state, cart: { status: "error", message: event.message } };
    case "ActionStarted":
      return { ...state, updating: true };
    case "ActionEnded":
      return { ...state, updating: false };
  }
}

/** Whether the cart can be changed: once it has loaded, while no action is running, and while it isn't being checked out, which the server also refuses */
export function canChangeCart({ cart, checkout, updating }: ShopperCartState): boolean {
  return cart.status === "loaded" && !updating && checkout === null;
}
