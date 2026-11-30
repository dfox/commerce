import assert from "node:assert/strict";
import { describe, test } from "node:test";
import { applyEvent, idle } from "./actionState";

describe("applyEvent", () => {
  test("says an action is running from when it starts until it ends", () => {
    const started = applyEvent(idle, { type: "ActionStarted" });

    assert.equal(started.running, true);
    assert.equal(applyEvent(started, { type: "ActionEnded" }).running, false);
  });
});
