import { responseError, httpError } from "../../apiError";
import type { ProductAttributeInput } from "../attribute/attributes";
import i18n, { apiFetch } from "../../i18n";
import type { Money } from "../../money";

type Translations = Record<string, { name: string; description: string }>;

// Matches AdminFamily.kt on the server: a family as an admin sees it. A product hasn't joined if
// adding it stopped part way.
export type AdminFamily = {
  id: string;
  version: number;
  name: string;
  translations: Translations;
  attributes: { attributeId: string; name: string }[];
  products: AdminFamilyProduct[];
};

export type AdminFamilyProduct = {
  id: string;
  sku: string;
  name: string;
  price: Money;
  values: Record<string, string>;
  joined: boolean;
};

/** A product's value for one of the attributes its family's products differ by */
export type FamilyValue = { attributeId: string; value: string };

export type NewVariant = {
  sku: string;
  translations: Translations;
  attributes: ProductAttributeInput[];
  price: string;
  values: FamilyValue[];
};

export async function fetchFamily(id: string, signal?: AbortSignal): Promise<AdminFamily> {
  const response = await apiFetch(`/admin/families/${id}`, { signal });
  if (!response.ok) {
    throw httpError(i18n.t("errors.loadFamily"), response);
  }
  return response.json();
}

async function sendFamily(method: string, path: string, body: unknown): Promise<void> {
  const response = await apiFetch(`/admin/families${path}`, {
    method,
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(body),
  });
  if (!response.ok) {
    throw await responseError(response, i18n.t("errors.changeFamily"));
  }
}

/** Makes a family from a product, whose products will differ by the attributes of `values`, in that order */
export function createFamily(productId: string, values: FamilyValue[]): Promise<void> {
  return sendFamily("POST", "", { productId, values });
}

export function updateFamilyText({ id, version }: AdminFamily, translations: Translations): Promise<void> {
  return sendFamily("PUT", `/${id}/text`, { version, translations });
}

export function changeFamilyAttributes({ id, version }: AdminFamily, attributes: string[]): Promise<void> {
  return sendFamily("PUT", `/${id}/attributes`, { version, attributes });
}

/** Puts a product that exists already in the family, which also finishes adding one that stopped part way */
export function addFamilyProduct({ id, version }: AdminFamily, sku: string, values: FamilyValue[]): Promise<void> {
  return sendFamily("POST", `/${id}/products`, { version, sku, values });
}

/** Makes a new product in the family */
export function addFamilyVariant({ id, version }: AdminFamily, variant: NewVariant): Promise<void> {
  return sendFamily("POST", `/${id}/variants`, { version, ...variant });
}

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
