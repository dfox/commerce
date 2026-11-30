import { LANGUAGES } from "../../i18n";
import type { ProductAttributeInput } from "./types";

/** Every language the form offers, as well as any that the attribute already has */
export function editableNames(names: Record<string, string> = {}): Record<string, string> {
  return { ...Object.fromEntries(LANGUAGES.map(({ code }) => [code, ""])), ...names };
}

/**
 * The names that were filled in. A blank one is left out, so clearing a language removes its
 * name, and the server says so if that leaves no name in English.
 */
export function filledInNames(names: Record<string, string>): Record<string, string> {
  return Object.fromEntries(Object.entries(names).filter(([, name]) => name.trim() !== ""));
}

/** `values` with what was typed added, unless it's blank or already there */
export function withValue(values: string[], typed: string): string[] {
  const value = typed.trim();
  return value === "" || values.includes(value) ? values : [...values, value];
}

/** The attributes that have values, as the server takes them */
export function attributeInputs(attributes: ProductAttributeInput[]): ProductAttributeInput[] {
  return attributes.filter(({ values }) => values.length > 0);
}
