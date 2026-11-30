import assert from "node:assert/strict";
import { describe, test } from "node:test";
import { statusAfter } from "./connectionState";

describe("statusAfter", () => {
  test("says it's connected once the stream opens", () => {
    assert.equal(statusAfter({ type: "Connected" }), "connected");
  });

  test("says it's connecting again when the stream drops and is trying to come back", () => {
    assert.equal(statusAfter({ type: "ConnectionLost", closed: false }), "connecting");
  });

  test("says it's disconnected when the stream has closed for good", () => {
    assert.equal(statusAfter({ type: "ConnectionLost", closed: true }), "disconnected");
  });
});
