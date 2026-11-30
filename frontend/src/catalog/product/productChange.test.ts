import assert from "node:assert/strict";
import { describe, test } from "node:test";
import { describeChange } from "./productChange";

describe("describeChange", () => {
  test("shows a price change as both prices, formatted", () => {
    const change = {
      type: "PRICE_CHANGED",
      from: { amount: "30.00", currency: "USD" },
      to: { amount: "25.5", currency: "USD" },
    } as const;

    assert.equal(describeChange(change), "Price: $30.00 → $25.50");
  });

  test("shows a name change as both names", () => {
    assert.equal(
      describeChange({ type: "NAME_CHANGED", from: "Lamp", to: "Desk Lamp" }),
      "Name: Lamp → Desk Lamp",
    );
  });

  test("only says that a description changed, since the new one is already showing", () => {
    assert.equal(
      describeChange({ type: "DESCRIPTION_CHANGED", from: "A lamp", to: "A brighter lamp" }),
      "The description has changed",
    );
  });
});
