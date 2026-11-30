import { httpError } from "../../apiError";
import i18n, { apiFetch } from "../../i18n";
import { pagePath } from "../../paging";
import { pickParams } from "./facets";
import type { Facet, Picked } from "./types";

export async function fetchFacets(query: string, picked: Picked, signal?: AbortSignal): Promise<Facet[]> {
  const response = await apiFetch(pagePath("/products/facets", null, query, pickParams(picked)), { signal });
  if (!response.ok) {
    throw httpError(i18n.t("errors.loadFacets"), response);
  }
  return response.json();
}

// The search is kept up from the products topic, so writing it again from there puts right one
// that has fallen out of step
export async function rebuildSearch(): Promise<void> {
  const response = await apiFetch("/admin/search/rebuild", { method: "POST" });
  if (!response.ok) {
    throw httpError(i18n.t("errors.rebuildSearch"), response);
  }
}
