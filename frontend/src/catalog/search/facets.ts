import { httpError } from "../../apiError";
import i18n, { apiFetch } from "../../i18n";
import { pagePath } from "../../paging";

/** Matches Facet.kt on the server: an attribute the product list can be narrowed by */
export type Facet = {
  attributeId: string;
  name: string;
  values: { value: string; count: number; picked: boolean }[];
};

/** The attribute values a shopper has picked, which the server matches exactly */
export type Picked = { attributeId: string; value: string }[];

/** How many of a facet's values show before the shopper asks for them all */
export const SHOWN_VALUES = 5;

/**
 * The values a facet shows before the shopper asks for them all: the most common, which the server
 * sends first, and any picked further down, so a picked box is never hidden
 */
export function shownValues<V extends { picked: boolean }>(values: V[], limit = SHOWN_VALUES): V[] {
  return values.filter((value, index) => index < limit || value.picked);
}

/** Picks the value, or unpicks it if it's picked already */
export function togglePick(picked: Picked, attributeId: string, value: string): Picked {
  const isPicked = picked.some((pick) => pick.attributeId === attributeId && pick.value === value);
  return isPicked
    ? picked.filter((pick) => pick.attributeId !== attributeId || pick.value !== value)
    : [...picked, { attributeId, value }];
}

/**
 * The query parameters that ask the server for only what's picked. The ID can't hold a colon, so
 * the server reads the value as everything after the first one.
 */
export function pickParams(picked: Picked): [string, string][] {
  return picked.map(({ attributeId, value }): [string, string] => ["attribute", `${attributeId}:${value}`]);
}

/**
 * The same text for the same picks in any order, so that a list can tell when what's picked has
 * changed and read it again from the first page
 */
export function pickedKey(picked: Picked): string {
  return pickParams(picked)
    .map(([, param]) => param)
    .sort()
    .join("\n");
}

export async function fetchFacets(query: string, picked: Picked, signal?: AbortSignal): Promise<Facet[]> {
  const response = await apiFetch(pagePath("/products/facets", null, query, pickParams(picked)), { signal });
  if (!response.ok) {
    throw httpError(i18n.t("errors.loadFacets"), response);
  }
  return response.json();
}
