import assert from "node:assert/strict";
import { describe, test } from "node:test";
import { productChoosing } from "./families";
import type { FamilyDetails, FamilyProduct } from "./types";

function product(id: string, color: string, size: string, available = 1): FamilyProduct {
  return { id, values: { color, size }, available };
}

function family(...products: FamilyProduct[]): FamilyDetails {
  return {
    id: "hoodie",
    name: "Hoodie",
    description: "A hoodie",
    options: [
      { attributeId: "color", name: "Color", values: ["Black", "Red"] },
      { attributeId: "size", name: "Size", values: ["M", "L"] },
    ],
    products,
  };
}

describe("productChoosing", () => {
  const blackM = product("black-m", "Black", "M");
  const blackL = product("black-l", "Black", "L");
  const redM = product("red-m", "Red", "M");
  const redL = product("red-l", "Red", "L");

  test("keeps what's chosen for the other options", () => {
    const hoodies = family(blackM, blackL, redM, redL);

    assert.equal(productChoosing(hoodies, blackL, "color", "Red"), redL);
    assert.equal(productChoosing(hoodies, redM, "size", "L"), redL);
  });

  test("gives another size if the color doesn't come in this one, so every product can be reached", () => {
    assert.equal(productChoosing(family(blackM, redL), blackM, "color", "Red"), redL);
  });

  test("refuses a size the color doesn't come in", () => {
    assert.equal(productChoosing(family(blackM, redL), blackM, "size", "L"), undefined);
  });

  test("passes over a product that's sold out", () => {
    const soldOut = product("red-m", "Red", "M", 0);

    assert.equal(productChoosing(family(blackM, soldOut, redL), blackM, "color", "Red"), redL);
    assert.equal(productChoosing(family(blackM, soldOut), blackM, "color", "Red"), undefined);
  });

  test("keeps earlier choices before later ones", () => {
    const options = ["color", "size", "fit"].map((id) => ({ attributeId: id, name: id, values: [] }));
    const of = (id: string, color: string, size: string, fit: string) => ({ id, values: { color, size, fit }, available: 1 });
    const current = of("1", "Black", "M", "Slim");
    const sameFit = of("2", "Red", "L", "Slim");
    const sameSize = of("3", "Red", "M", "Loose");

    assert.equal(
      productChoosing({ ...family(), options, products: [current, sameFit, sameSize] }, current, "color", "Red"),
      sameSize,
    );
  });
});
