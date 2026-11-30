import assert from "node:assert/strict";
import { describe, test } from "node:test";
import { applyEvent, initialRevenue } from "./revenueState";

describe("applyEvent", () => {
  test("shows the total the server sent last", () => {
    const first = applyEvent(initialRevenue, { type: "TotalReceived", total: { amount: "10.00", currency: "USD" } });

    assert.deepEqual(applyEvent(first, { type: "TotalReceived", total: { amount: "25.00", currency: "USD" } }).total, {
      amount: "25.00",
      currency: "USD",
    });
  });

  test("keeps the last total while the stream reconnects, since the server sends it again on connecting", () => {
    const shown = applyEvent(initialRevenue, { type: "TotalReceived", total: { amount: "10.00", currency: "USD" } });

    assert.deepEqual(applyEvent(shown, { type: "ConnectionLost", closed: false }).total, { amount: "10.00", currency: "USD" });
  });
});
