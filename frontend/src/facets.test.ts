import assert from "node:assert/strict";
import { describe, test } from "node:test";
import { pickedKey, pickParams, shownValues, togglePick } from "./facets";

describe("togglePick", () => {
  test("picks a value that isn't picked", () => {
    assert.deepEqual(togglePick([], "color", "Blue"), [{ attributeId: "color", value: "Blue" }]);
  });

  test("unpicks a value that is, leaving the rest", () => {
    const picked = [
      { attributeId: "color", value: "Blue" },
      { attributeId: "color", value: "Red" },
    ];

    assert.deepEqual(togglePick(picked, "color", "Blue"), [{ attributeId: "color", value: "Red" }]);
  });

  test("keeps the same value of another attribute apart, since values belong to their attribute", () => {
    const picked = [{ attributeId: "color", value: "Black" }];

    assert.deepEqual(togglePick(picked, "trim", "Black"), [
      { attributeId: "color", value: "Black" },
      { attributeId: "trim", value: "Black" },
    ]);
  });

  test("tells values apart by case, as the server does", () => {
    assert.equal(togglePick([{ attributeId: "color", value: "Blue" }], "color", "blue").length, 2);
  });
});

describe("pickParams", () => {
  test("gives each pick as the attribute's ID, a colon and the value, keeping any colon in the value", () => {
    assert.deepEqual(pickParams([{ attributeId: "size", value: "Ratio 1:2" }]), [["attribute", "size:Ratio 1:2"]]);
  });
});

describe("pickedKey", () => {
  test("is the same for the same picks in any order", () => {
    const blue = { attributeId: "color", value: "Blue" };
    const cotton = { attributeId: "material", value: "Cotton" };

    assert.equal(pickedKey([blue, cotton]), pickedKey([cotton, blue]));
    assert.notEqual(pickedKey([blue]), pickedKey([blue, cotton]));
  });
});

describe("shownValues", () => {
  const values = ["Black", "Olive", "Teal", "Red"].map((value) => ({ value, picked: value === "Red" }));

  test("shows the first values, which the server sends most common first", () => {
    assert.deepEqual(
      shownValues(values.slice(0, 3), 2).map(({ value }) => value),
      ["Black", "Olive"],
    );
  });

  test("shows a picked value further down too, so a picked box is never hidden", () => {
    assert.deepEqual(
      shownValues(values, 2).map(({ value }) => value),
      ["Black", "Olive", "Red"],
    );
  });
});
