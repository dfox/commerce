import assert from "node:assert/strict";
import { describe, test } from "node:test";
import { applyEvent, loading, type LoadState } from "./loadState";

describe("applyEvent", () => {
  test("keeps what the server sent", () => {
    assert.deepEqual(applyEvent(loading, { type: "Loaded", value: "home" }), { status: "loaded", value: "home" });
  });

  test("shows why it couldn't be read", () => {
    assert.deepEqual(applyEvent(loading, { type: "LoadFailed", message: "Could not load" }), { status: "error", message: "Could not load" });
  });

  test("replaces what was read before with what arrives next, without going back to loading", () => {
    const before: LoadState<string> = { status: "loaded", value: "home" };

    assert.deepEqual(applyEvent(before, { type: "Loaded", value: "sale" }), { status: "loaded", value: "sale" });
  });
});
