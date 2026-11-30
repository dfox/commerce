import { DEFAULT_LANGUAGE, LANGUAGES } from "../../i18n";
import type { ProductAttributeInput } from "../attribute/types";
import type { FieldProblem } from "../../types";
import type { AdminProduct, Translations } from "./types";

/** Every language the form offers, as well as any that the product already has */
export function editableTexts(translations: Translations = {}): Translations {
  const empty = Object.fromEntries(
    LANGUAGES.map(({ code }) => [code, { name: "", description: "" }]),
  );
  return { ...empty, ...translations };
}

/** Clearing a language removes its translation, but the default language always stays */
export function filledInTexts(texts: Translations): Translations {
  return Object.fromEntries(
    Object.entries(texts).filter(
      ([code, { name, description }]) =>
        code === DEFAULT_LANGUAGE || name.trim() !== "" || description.trim() !== "",
    ),
  );
}

export function isInvalid(problems: FieldProblem[], field: string): boolean {
  return problems.some((problem) => problem.field === field);
}

/** The languages that the problems are about, including one whose translation is missing */
export function languagesWithProblems(problems: FieldProblem[]): string[] {
  return LANGUAGES.map(({ code }) => code).filter((code) =>
    problems.some(
      (problem) =>
        problem.field === `translations.${code}` ||
        problem.field.startsWith(`translations.${code}.`) ||
        (problem.error === "MISSING_KEY" && problem.expected === code),
    ),
  );
}

/** A product's values for each attribute, as the form edits them */
export function editableAttributes(product?: AdminProduct): ProductAttributeInput[] {
  return product?.attributes.map(({ attributeId, values }) => ({ attributeId, values })) ?? [];
}
