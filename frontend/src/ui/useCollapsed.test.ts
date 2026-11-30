import assert from "node:assert/strict";
import { afterEach, describe, test } from "node:test";
import { savedCollapsed } from "./useCollapsed";

describe("savedCollapsed", () => {
  afterEach(() => {
    Reflect.deleteProperty(globalThis, "localStorage");
  });

  test("reads a part as expanded when storage can't be read, as in a private window", () => {
    assert.equal(savedCollapsed("cartCollapsed"), false);
  });

  test("reads a part as expanded when it was never collapsed", () => {
    Object.assign(globalThis, { localStorage: { getItem: () => null } });

    assert.equal(savedCollapsed("cartCollapsed"), false);
  });

  test("reads a part as collapsed when it was left collapsed", () => {
    Object.assign(globalThis, { localStorage: { getItem: (key: string) => (key === "cartCollapsed" ? "true" : null) } });

    assert.equal(savedCollapsed("cartCollapsed"), true);
  });
});
