import { describe, expect, test } from "vitest";
import { editableTexts, filledInTexts, languagesWithProblems } from "./AdminApp";

describe("editableTexts", () => {
  test("offers every language as well as any the product already has", () => {
    expect(editableTexts({ en: { name: "Lamp", description: "A lamp" }, "es-MX": { name: "Lamparita", description: "Una" } })).toEqual({
      en: { name: "Lamp", description: "A lamp" },
      es: { name: "", description: "" },
      "es-MX": { name: "Lamparita", description: "Una" },
    });
  });
});

describe("filledInTexts", () => {
  test("leaves out an empty language but always keeps the default", () => {
    expect(
      filledInTexts({
        en: { name: "", description: "" },
        es: { name: " ", description: "\t" },
        fr: { name: "", description: "Une lampe" },
      }),
    ).toEqual({
      en: { name: "", description: "" },
      fr: { name: "", description: "Une lampe" },
    });
  });
});

describe("languagesWithProblems", () => {
  test("finds a problem in a language's fields, with its tag, or as its missing translation", () => {
    expect(languagesWithProblems([{ field: "translations.es.name", error: "REQUIRED" }])).toEqual(["es"]);
    expect(languagesWithProblems([{ field: "translations.es", error: "NO_LANGUAGE", actual: "es" }])).toEqual(["es"]);
    expect(languagesWithProblems([{ field: "translations", error: "MISSING_KEY", expected: "en" }])).toEqual(["en"]);
  });

  test("doesn't mistake a longer tag for the language, or a problem elsewhere", () => {
    expect(
      languagesWithProblems([
        { field: "translations.es-MX.name", error: "REQUIRED" },
        { field: "price", error: "NOT_AN_AMOUNT" },
      ]),
    ).toEqual([]);
  });
});
