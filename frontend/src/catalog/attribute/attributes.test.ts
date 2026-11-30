import assert from "node:assert/strict";
import { describe, test } from "node:test";
import { attributeInputs, editableNames, filledInNames, withValue } from "./attributes";

describe("editableNames", () => {
  test("offers every language as well as any the attribute already has", () => {
    assert.deepEqual(editableNames({ en: "Color", "es-MX": "Color" }), { en: "Color", es: "", "es-MX": "Color" });
  });
});

describe("filledInNames", () => {
  test("leaves out a blank name, even in English, so the server can say it's missing", () => {
    assert.deepEqual(filledInNames({ en: " ", es: "Color" }), { es: "Color" });
  });
});

describe("withValue", () => {
  test("adds what was typed, trimmed", () => {
    assert.deepEqual(withValue(["Blue"], " Red "), ["Blue", "Red"]);
  });

  test("ignores a blank value and one that's already there", () => {
    assert.deepEqual(withValue(["Blue"], "  "), ["Blue"]);
    assert.deepEqual(withValue(["Blue"], "Blue "), ["Blue"]);
  });

  test("keeps a value that differs only in case, since the server tells them apart", () => {
    assert.deepEqual(withValue(["Blue"], "blue"), ["Blue", "blue"]);
  });
});

describe("attributeInputs", () => {
  test("leaves out an attribute whose values were all removed", () => {
    assert.deepEqual(
      attributeInputs([
        { attributeId: "color", values: [] },
        { attributeId: "material", values: ["Cotton"] },
      ]),
      [{ attributeId: "material", values: ["Cotton"] }],
    );
  });
});
