import assert from "node:assert/strict";
import { describe, test } from "node:test";
import { actorKey, recordsPath, recordsTargetIn } from "./records";

describe("actorKey", () => {
  test("names each kind of actor as a record's header does", () => {
    assert.deepEqual(
      [
        actorKey({ kind: "SHOPPER", id: "s1" }),
        actorKey({ kind: "ADMIN", id: "a1" }),
        actorKey({ kind: "VISITOR" }),
        actorKey({ kind: "PROCESS", name: "cart-expiry" }),
      ],
      ["shopper:s1", "admin:a1", "visitor", "process:cart-expiry"],
    );
  });
});

describe("recordsTargetIn", () => {
  test("reads back what recordsPath writes, for a correlation ID and for an actor", () => {
    const targets = [
      { kind: "correlation", id: "5f0c6a52-6b3f-4c1e-9a4d-2f1f8d6d0a11" },
      { kind: "actor", actor: "shopper:7d2c4e10-1b2a-4c3d-8e9f-a0b1c2d3e4f5" },
    ] as const;

    for (const target of targets) {
      assert.deepEqual(recordsTargetIn(recordsPath(target).slice(recordsPath(target).indexOf("?"))), target);
    }
  });

  test("asks for nothing when neither is given, or both are blank", () => {
    assert.equal(recordsTargetIn(""), null);
    assert.equal(recordsTargetIn("?correlationId=%20&actor="), null);
  });

  test("prefers the correlation ID when both are given", () => {
    assert.deepEqual(recordsTargetIn("?correlationId=c1&actor=visitor"), { kind: "correlation", id: "c1" });
  });
});
