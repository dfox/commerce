import { afterEach, describe, test } from "node:test";
import assert from "node:assert/strict";
import { cleanup, render, waitFor } from "@testing-library/react";
import { OrdersTable } from "./OrdersTable";
import type { Order, ReturnStatus } from "./types";

const realFetch = globalThis.fetch;

afterEach(() => {
  cleanup();
  globalThis.fetch = realFetch;
});

const USD = (amount: string) => ({ amount, currency: "USD" });

/** An order of one lamp, with a return of it that's got as far as [status] */
function order(status: ReturnStatus): Order {
  return {
    id: "order-1",
    placedAt: "2026-01-01T12:00:00Z",
    lines: [{ productId: "lamp", name: "Lamp", quantity: 1, unitPrice: USD("10.00"), returnable: 0, photo: null }],
    total: USD("10.00"),
    returns: [{ id: "return-1", startedAt: "2026-01-01T12:05:00Z", status, lines: [{ productId: "lamp", quantity: 1 }], amount: USD("10.00") }],
  };
}

function page(orders: Order[]): Response {
  return new Response(JSON.stringify({ items: orders, next: null }), { headers: { "Content-Type": "application/json" } });
}

describe("OrdersTable", () => {
  test("a refresh that fails while a return is in progress doesn't stop the next", async () => {
    // The return has started, then one refresh fails, then it's refunded
    const answers = [() => page([order("STARTED")]), () => new Response("Down", { status: 500 }), () => page([order("REFUNDED")])];
    let asked = 0;
    globalThis.fetch = async () => answers[Math.min(asked++, answers.length - 1)]();

    render(<OrdersTable version={0} onError={() => {}} />);

    // Each refresh waits a second after the one before
    await waitFor(() => assert.equal(asked, 3), { timeout: 5000 });
  });
});
