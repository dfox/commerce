import { describe, test, afterEach } from "node:test";
import assert from "node:assert/strict";
import { apiFetch, retryWaitOf } from "./i18n";

const realFetch = globalThis.fetch;

/** Answers each request with the next of [statuses], saying to retry at once, and counts them */
function answering(...statuses: number[]): { calls: number } {
  const seen = { calls: 0 };
  globalThis.fetch = async () => {
    const status = statuses[Math.min(seen.calls, statuses.length - 1)];
    seen.calls++;
    return new Response(null, { status, headers: { "Retry-After": "0" } });
  };
  return seen;
}

describe("apiFetch", () => {
  afterEach(() => {
    globalThis.fetch = realFetch;
  });

  test("asks again for a read that a starting node answered with 503, until it's answered", async () => {
    const seen = answering(503, 503, 200);

    const response = await apiFetch("/products");

    assert.equal(response.status, 200);
    assert.equal(seen.calls, 3);
  });

  test("gives the 503 once a read has been asked three more times", async () => {
    const seen = answering(503);

    const response = await apiFetch("/products");

    assert.equal(response.status, 503);
    assert.equal(seen.calls, 4);
  });

  test("doesn't ask again for a write, since its 503 can be a payment refused as unavailable", async () => {
    const seen = answering(503, 200);

    const response = await apiFetch("/checkout/k1/complete", { method: "POST" });

    assert.equal(response.status, 503);
    assert.equal(seen.calls, 1);
  });

  test("sends the page to sign in, and back to it afterwards, when an admin's session has run out", async () => {
    answering(401);
    const assigned: string[] = [];
    const realLocation = globalThis.location;
    globalThis.location = { pathname: "/admin/log", search: "?kind=orders&id=1", assign: (to: string) => assigned.push(to) } as unknown as Location;
    try {
      const response = await apiFetch("/admin/orders");

      assert.equal(response.status, 401);
      assert.deepEqual(assigned, ["/auth/sign-in?to=%2Fadmin%2Flog%3Fkind%3Dorders%26id%3D1"]);
    } finally {
      globalThis.location = realLocation;
    }
  });

  test("doesn't ask again for an answer that isn't a 503", async () => {
    const seen = answering(500, 200);

    assert.equal((await apiFetch("/products")).status, 500);
    assert.equal(seen.calls, 1);
  });

  test("stops waiting when the request is cancelled", async () => {
    let calls = 0;
    globalThis.fetch = async () => {
      calls++;
      return new Response(null, { status: 503, headers: { "Retry-After": "5" } });
    };
    const controller = new AbortController();

    const request = apiFetch("/products", { signal: controller.signal });
    setTimeout(() => controller.abort(), 10);

    await assert.rejects(request);
    assert.equal(calls, 1);
  });
});

describe("retryWaitOf", () => {
  test("waits the seconds a Retry-After gives", () => {
    assert.equal(retryWaitOf("5"), 5000);
    assert.equal(retryWaitOf("0"), 0);
  });

  test("waits until the date a Retry-After gives", () => {
    const now = Date.parse("2026-01-01T12:00:00Z");

    assert.equal(retryWaitOf("Thu, 01 Jan 2026 12:00:03 GMT", now), 3000);
    assert.equal(retryWaitOf("Thu, 01 Jan 2026 11:59:00 GMT", now), 0);
  });

  test("waits a second for a Retry-After that's missing or can't be read", () => {
    assert.equal(retryWaitOf(null), 1000);
    assert.equal(retryWaitOf("soon"), 1000);
    assert.equal(retryWaitOf(""), 1000);
  });

  test("never waits longer than ten seconds, however long a Retry-After asks for", () => {
    assert.equal(retryWaitOf("600"), 10_000);
  });
});
