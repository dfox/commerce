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

  test("says it's connecting again when the stream drops and is trying to come back", () => {
    const connected = applyEvent(initialRevenue, { type: "Connected" });

    assert.equal(applyEvent(connected, { type: "ConnectionLost", closed: false }).status, "connecting");
  });

  test("says it's disconnected when the stream has closed for good", () => {
    assert.equal(applyEvent(initialRevenue, { type: "ConnectionLost", closed: true }).status, "disconnected");
  });

  test("keeps the last total while the stream reconnects, since the server sends it again on connecting", () => {
    const shown = applyEvent(initialRevenue, { type: "TotalReceived", total: { amount: "10.00", currency: "USD" } });

    assert.deepEqual(applyEvent(shown, { type: "ConnectionLost", closed: false }).total, { amount: "10.00", currency: "USD" });
  });
});
