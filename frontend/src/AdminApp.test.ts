import assert from "node:assert/strict";
import { describe, test } from "node:test";
import { editableTexts, filledInTexts, languagesWithProblems, movedPhotos } from "./AdminApp";

describe("editableTexts", () => {
  test("offers every language as well as any the product already has", () => {
    assert.deepEqual(editableTexts({ en: { name: "Lamp", description: "A lamp" }, "es-MX": { name: "Lamparita", description: "Una" } }), {
      en: { name: "Lamp", description: "A lamp" },
      es: { name: "", description: "" },
      "es-MX": { name: "Lamparita", description: "Una" },
    });
  });
});

describe("filledInTexts", () => {
  test("leaves out an empty language but always keeps the default", () => {
    assert.deepEqual(
      filledInTexts({
        en: { name: "", description: "" },
        es: { name: " ", description: "\t" },
        fr: { name: "", description: "Une lampe" },
      }),
      {
        en: { name: "", description: "" },
        fr: { name: "", description: "Une lampe" },
      },
    );
  });
});

describe("languagesWithProblems", () => {
  test("finds a problem in a language's fields, with its tag, or as its missing translation", () => {
    assert.deepEqual(languagesWithProblems([{ field: "translations.es.name", error: "REQUIRED" }]), ["es"]);
    assert.deepEqual(languagesWithProblems([{ field: "translations.es", error: "NO_LANGUAGE", actual: "es" }]), ["es"]);
    assert.deepEqual(languagesWithProblems([{ field: "translations", error: "MISSING_KEY", expected: "en" }]), ["en"]);
  });

  test("doesn't mistake a longer tag for the language, or a problem elsewhere", () => {
    assert.deepEqual(
      languagesWithProblems([
        { field: "translations.es-MX.name", error: "REQUIRED" },
        { field: "price", error: "NOT_AN_AMOUNT" },
      ]),
      [],
    );
  });
});

describe("movedPhotos", () => {
  test("moves a photo one place earlier, keeping the others in order", () => {
    assert.deepEqual(movedPhotos(["a", "b", "c"], 2, -1), ["a", "c", "b"]);
  });

  test("moves a photo one place later, so the first can stop being the main one", () => {
    assert.deepEqual(movedPhotos(["a", "b", "c"], 0, 1), ["b", "a", "c"]);
  });

  test("leaves the photos it was given as they were", () => {
    const photos = ["a", "b"];
    movedPhotos(photos, 0, 1);
    assert.deepEqual(photos, ["a", "b"]);
  });
});
