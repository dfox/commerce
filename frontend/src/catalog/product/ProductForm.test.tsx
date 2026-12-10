import { afterEach, describe, test } from "node:test";
import assert from "node:assert/strict";
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { ProductForm } from "./ProductForm";
import type { AdminProduct } from "./types";

const realFetch = globalThis.fetch;

afterEach(() => {
  cleanup();
  globalThis.fetch = realFetch;
});

function lamp(version: number, price: string): AdminProduct {
  return {
    id: "lamp",
    version,
    sku: "LAMP-1",
    name: "Lamp",
    description: "A lamp",
    translations: { en: { name: "Lamp", description: "A lamp" } },
    attributes: [],
    price: { amount: price, currency: "USD" },
    stock: { onHand: 0, reserved: 0, available: 0 },
    photos: [],
    familyId: null,
  };
}

function json(body: unknown): Response {
  return new Response(JSON.stringify(body), { headers: { "Content-Type": "application/json" } });
}

describe("ProductForm", () => {
  test("after a save the form shows the product the page reloads, not what the save answered", async () => {
    let saved = false;
    globalThis.fetch = async (input, init) => {
      const path = String(input);
      if (init?.method === "PUT") {
        saved = true;
        // What the save answered, which the form mustn't trust
        return json(lamp(2, "99.00"));
      }
      return path.includes("/facets") ? json([]) : json({ items: [], next: null });
    };
    // The page runs the action, then reloads the product, which the test passes in below
    const run = async (action: () => Promise<void>) => action();
    const { rerender } = render(<ProductForm product={lamp(1, "10.00")} disabled={false} run={run} onError={() => {}} />);

    fireEvent.change(screen.getByLabelText("Price (USD)"), { target: { value: "15.00" } });
    fireEvent.click(screen.getByRole("button", { name: "Save changes" }));
    await waitFor(() => assert.equal(saved, true));
    // Another admin changed it again before the page reloaded it
    rerender(<ProductForm product={lamp(3, "20.00")} disabled={false} run={run} onError={() => {}} />);

    await waitFor(() => assert.equal((screen.getByLabelText("Price (USD)") as HTMLInputElement).value, "20.00"));
  });
});
