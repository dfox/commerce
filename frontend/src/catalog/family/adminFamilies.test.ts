import assert from "node:assert/strict";
import { describe, test } from "node:test";
import { suggestedSku, toggled, variantTexts } from "./adminFamilies";

describe("suggestedSku", () => {
  test("adds the start of each value, in capitals", () => {
    assert.equal(suggestedSku("HOOD", ["Black", "M"]), "HOOD-BLA-M");
  });

  test("leaves out a value with nothing a SKU can hold", () => {
    assert.equal(suggestedSku("HOOD", ["", "½"]), "HOOD");
  });
});

describe("variantTexts", () => {
  test("adds the values to the name in every language, and keeps the description", () => {
    assert.deepEqual(
      variantTexts(
        { en: { name: "Hoodie", description: "Warm" }, es: { name: "Sudadera", description: "Cálida" } },
        ["Black", "M"],
      ),
      { en: { name: "Hoodie, Black, M", description: "Warm" }, es: { name: "Sudadera, Black, M", description: "Cálida" } },
    );
  });

  test("leaves the name as it is until a value is typed", () => {
    assert.equal(variantTexts({ en: { name: "Hoodie", description: "Warm" } }, ["", " "]).en.name, "Hoodie");
  });
});

describe("toggled", () => {
  test("adds a new one last, so the order is the one they were picked in", () => {
    assert.deepEqual(toggled(["color"], "size"), ["color", "size"]);
  });

  test("takes out one that's there", () => {
    assert.deepEqual(toggled(["color", "size"], "color"), ["size"]);
  });
});
