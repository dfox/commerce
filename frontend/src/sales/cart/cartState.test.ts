import assert from "node:assert/strict";
import { describe, test } from "node:test";
import { applyEvent, canChangeCart, initialShopperCart, type ShopperCartState } from "./cartState";
import type { Cart } from "./types";
import type { Checkout } from "../checkout/types";

const usd = (amount: string) => ({ amount, currency: "USD" });

const cart: Cart = { id: "c1", items: [], total: usd("0.00") };

const checkout: Checkout = { id: "k1", cartId: "c1", status: "STARTED", expiresAt: "2026-01-01T12:05:00Z", items: [], total: usd("0.00") };

// Loaded, with no checkout and no action running
const loaded: ShopperCartState = { cart: { status: "loaded", cart }, checkout: null, updating: false };

describe("applyEvent", () => {
  test("keeps the cart and its checkout as the server sent them", () => {
    const state = applyEvent(initialShopperCart, { type: "CartLoaded", cart, checkout });

    assert.deepEqual(state, { cart: { status: "loaded", cart }, checkout, updating: false });
  });

  test("shows why the cart couldn't be read", () => {
    const state = applyEvent(initialShopperCart, { type: "CartLoadFailed", message: "Could not load the cart" });

    assert.deepEqual(state.cart, { status: "error", message: "Could not load the cart" });
  });

  test("says an action is running from when it starts until it ends, and keeps the cart meanwhile", () => {
    const started = applyEvent(loaded, { type: "ActionStarted" });

    assert.deepEqual(started, { ...loaded, updating: true });
    assert.deepEqual(applyEvent(started, { type: "ActionEnded" }), loaded);
  });
});

describe("canChangeCart", () => {
  test("lets a loaded cart change", () => {
    assert.equal(canChangeCart(loaded), true);
  });

  test("doesn't let a cart change before it has loaded, since there's no cart to change", () => {
    assert.equal(canChangeCart(initialShopperCart), false);
  });

  test("doesn't let a cart change while an action is running", () => {
    assert.equal(canChangeCart({ ...loaded, updating: true }), false);
  });

  test("doesn't let a cart change while it's being checked out, which the server also refuses", () => {
    assert.equal(canChangeCart({ ...loaded, checkout }), false);
  });
});
