import type { Translations } from "../product/types";
import { LANGUAGES } from "../../i18n";
import type { FamilyValue } from "./types";
import type { Attribute } from "../attribute/types";

/** A SKU to start from for a variant, such as "HOOD-BLA-M" for a black one in M of the family of "HOOD" */
export function suggestedSku(sku: string, values: string[]): string {
  const parts = values.map((value) => value.toUpperCase().replace(/[^A-Z0-9]/g, "").slice(0, 3));
  return [sku, ...parts.filter((part) => part !== "")].join("-");
}

/** The family's text with a variant's values after its name in each language, such as "Hoodie, Black, M" */
export function variantTexts(family: Translations, values: string[]): Translations {
  const given = values.filter((value) => value.trim() !== "");
  return Object.fromEntries(
    Object.entries(family).map(([code, { name, description }]) => [code, { name: [name, ...given].join(", "), description }]),
  );
}

/** `ids` with `id` after the others, or without it if it's there, so the order is the one they were picked in */
export function toggled(ids: string[], id: string): string[] {
  return ids.includes(id) ? ids.filter((other) => other !== id) : [...ids, id];
}

export function namesOf(attributes: Attribute[], ids: string[]): { attributeId: string; name: string }[] {
  return ids.map((id) => ({ attributeId: id, name: attributes.find((attribute) => attribute.id === id)?.name ?? id }));
}

export function valuesFor(ids: string[], values: Record<string, string>): FamilyValue[] {
  return ids.map((attributeId) => ({ attributeId, value: values[attributeId] ?? "" }));
}

export function languageName(code: string): string {
  return LANGUAGES.find((language) => language.code === code)?.name ?? code;
}
