import { afterEach, describe, test } from "node:test";
import assert from "node:assert/strict";
import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { CartItems } from "./CartItems";
import type { CartItem } from "./types";
import type { ProductChange } from "../../catalog/published/types";

afterEach(cleanup);

const USD = (amount: string) => ({ amount, currency: "USD" });

function item(productId: string, name: string, changes: ProductChange[] = []): CartItem {
  return {
    productId,
    productVersion: 1,
    sku: `SKU-${productId}`,
    name,
    description: "",
    quantity: 1,
    unitPrice: USD("10.00"),
    lineTotal: USD("10.00"),
    updatedAt: "2026-01-01T12:00:00Z",
    changes,
    photos: [],
  };
}

const lamp = item("lamp", "Lamp");
const chair = item("chair", "Chair");
const repriced = item("desk", "Desk", [{ type: "PRICE_CHANGED", from: USD("10.00"), to: USD("12.00") }]);

/** The cart's items as the page passes them, with a new array each time, as the page makes */
function cart(items: CartItem[], canUpdate = true) {
  return (
    <CartItems
      items={[...items]}
      canUpdate={canUpdate}
      onIncrease={() => {}}
      onDecrease={() => {}}
      onRemove={() => {}}
      onAcknowledge={() => {}}
    />
  );
}

/**
 * What has focus, by its label, ID or text, or the tag of one with none. A failed check of two
 * elements would print each in full, which a DOM node's links make too large to print.
 */
function focused(): string {
  const element = document.activeElement;
  return element?.getAttribute("aria-label") || element?.id || element?.textContent || element?.tagName || "nothing";
}

/** Focuses the button and presses it, as a keyboard user does */
function press(button: HTMLElement) {
  button.focus();
  fireEvent.click(button);
}

describe("CartItems", () => {
  test("removing an item moves focus to the item that took its place, after the page renders again while it's removed", () => {
    const { rerender } = render(cart([lamp, chair]));
    press(screen.getByLabelText("Remove Chair from cart"));

    // The action starting renders the page again, with the item still there
    rerender(cart([lamp, chair], false));
    rerender(cart([lamp]));

    assert.equal(focused(), "Remove Lamp from cart");
  });

  test("removing the last item moves focus to the message that the cart is empty", () => {
    const { rerender } = render(cart([lamp]));
    press(screen.getByLabelText("Remove Lamp from cart"));

    rerender(cart([lamp], false));
    rerender(cart([]));

    assert.equal(focused(), "Your cart is empty.");
  });

  test("dismissing an item's changes moves focus to its name, after the page renders again while it's saved", () => {
    const { rerender } = render(cart([repriced]));
    press(screen.getByLabelText("Dismiss changes to Desk"));

    rerender(cart([repriced], false));
    rerender(cart([{ ...repriced, changes: [] }]));

    assert.equal(focused(), "item-desk");
  });

  test("an item that's still there after removing it failed keeps focus on its button", () => {
    const { rerender } = render(cart([lamp, chair]));
    press(screen.getByLabelText("Remove Chair from cart"));

    rerender(cart([lamp, chair], false));
    rerender(cart([lamp, chair]));

    assert.equal(focused(), "Remove Chair from cart");
  });
});
