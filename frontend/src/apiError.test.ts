import assert from "node:assert/strict";
import { describe, test } from "node:test";
import { httpError, InvalidProductError, responseError } from "./apiError";

function jsonResponse(body: unknown, status = 409): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json; charset=UTF-8" },
  });
}

describe("responseError", () => {
  test("shows why a replay failed in the server's own words", async () => {
    const error = await responseError(
      jsonResponse({ code: "REPLAY_FAILED", reason: "OrderRefused(error=OrderVersionConflict)" }),
      "Could not replay the dead letter",
    );

    assert.equal(error.message, "The replay failed: OrderRefused(error=OrderVersionConflict)");
  });

  test("names the dismissal reason's field when it's missing", async () => {
    const error = await responseError(
      jsonResponse({ code: "INVALID_DISMISSAL", problems: [{ field: "reason", error: "REQUIRED" }] }, 400),
      "Could not dismiss the dead letter",
    );

    assert.equal(error.message, "Why it shouldn't be handled is required");
  });

  test("names the search box when what was typed is too long", async () => {
    const error = await responseError(
      jsonResponse(
        { code: "INVALID_QUERY", problems: [{ field: "q", error: "MAX_LENGTH_EXCEEDED", expected: 200, actual: 201 }] },
        400,
      ),
      "Could not load products",
    );

    assert.equal(error.message, "Search can be at most 200 characters, not 201");
  });

  test("explains every shortage together", async () => {
    const error = await responseError(
      jsonResponse({
        code: "INSUFFICIENT_STOCK",
        shortages: [
          { productId: "a", name: "Lamp", available: 0 },
          { productId: "b", name: "Dutch Oven", available: 2 },
        ],
      }),
      "Could not add the item",
    );

    assert.equal(error.message, "Lamp sold out (popular choice!); Only 2 of Dutch Oven available");
  });

  test("explains a declined card by its reason", async () => {
    const error = await responseError(
      jsonResponse({ code: "PAYMENT_DECLINED", reason: "INSUFFICIENT_FUNDS" }, 402),
      "Could not place the order",
    );

    assert.equal(error.message, "Your card has insufficient funds. Try another card.");
  });

  test("says how many of a checkout's products are gone", async () => {
    const error = await responseError(
      jsonResponse({ code: "PRODUCTS_NOT_FOUND", productIds: ["a", "b"] }),
      "Could not place the order",
    );

    assert.equal(
      error.message,
      "2 items in your cart are no longer sold, so they can't be bought. Nothing was charged.",
    );
  });

  test("says how many of an item can still be returned", async () => {
    const error = await responseError(
      jsonResponse({ code: "RETURN_EXCEEDS_PURCHASE", productId: "a", returnable: 1 }, 400),
      "Could not return the items",
    );

    assert.equal(error.message, "Only 1 of an item can still be returned");
  });

  test("keeps an invalid product's problems, labelled by field", async () => {
    const problems = [
      { field: "sku", error: "PATTERN_MISMATCH" },
      { field: "translations.es.name", error: "REQUIRED" },
      { field: "translations.en.description", error: "MAX_LENGTH_EXCEEDED", expected: 2000, actual: 2001 },
      { field: "translations", error: "MISSING_KEY", expected: "en" },
      { field: "translations.es-mx", error: "DUPLICATE_KEY", actual: "es-MX" },
      { field: "price", error: "MAX_WHOLE_DIGITS_EXCEEDED", expected: 30, actual: 31 },
    ];

    const error = await responseError(jsonResponse({ code: "INVALID_PRODUCT", problems }, 400), "Could not save");

    assert.ok(error instanceof InvalidProductError);
    assert.deepEqual((error as InvalidProductError).problems, problems);
    assert.deepEqual(error.message.split("; "), [
      "SKU can't contain spaces",
      "Name (Español) is required",
      "Description (English) can be at most 2000 characters, not 2001",
      "The English translation is required",
      '"es-mx" is the same language as another translation',
      "Price can have at most 30 digits before the decimal point",
    ]);
  });

  test("names the field holding an ID that can't be read", async () => {
    const error = await responseError(
      jsonResponse({ code: "INVALID_DISMISSAL", problems: [{ field: "id", error: "INVALID_UUID", actual: "abc" }] }, 400),
      "Could not dismiss the dead letter",
    );

    assert.equal(error.message, 'id: "abc" isn\'t a valid ID');
  });

  test("falls back to the status for a failure the server doesn't explain", async () => {
    const response = new Response("", { status: 500 });

    const error = await responseError(response, "Could not save");

    assert.equal(error.message, httpError("Could not save", response).message);
    assert.ok(error.message.includes("500"));
  });
});
