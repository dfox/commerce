import assert from "node:assert/strict";
import { describe, test } from "node:test";
import { moved } from "./moved";

describe("moved", () => {
  test("moves an item one place earlier, keeping the others in order", () => {
    assert.deepEqual(moved(["a", "b", "c"], 2, -1), ["a", "c", "b"]);
  });

  test("moves an item one place later, so the first can stop being first", () => {
    assert.deepEqual(moved(["a", "b", "c"], 0, 1), ["b", "a", "c"]);
  });

  test("leaves the items it was given as they were", () => {
    const items = ["a", "b"];
    moved(items, 0, 1);
    assert.deepEqual(items, ["a", "b"]);
  });
});
