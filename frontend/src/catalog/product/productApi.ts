import { httpError } from "../../apiError";
import i18n, { apiFetch } from "../../i18n";
import { pagePath } from "../../paging";
import { pickParams } from "../search/facets";
import type { Page } from "../../types";
import type { Picked } from "../search/types";
import type { Listing, ProductDetails } from "./types";

export async function fetchProducts(
  after: string | null,
  query: string,
  picked: Picked,
  signal?: AbortSignal,
): Promise<Page<Listing>> {
  const response = await apiFetch(pagePath("/products", after, query, pickParams(picked)), { signal });
  if (!response.ok) {
    throw httpError(i18n.t("errors.loadProducts"), response);
  }
  return response.json();
}

/** The product, or null if there's none with that ID, which a link can still name */
export async function fetchProductDetails(id: string, signal?: AbortSignal): Promise<ProductDetails | null> {
  const response = await apiFetch(`/products/${encodeURIComponent(id)}`, { signal });
  if (response.status === 404 || response.status === 400) {
    return null;
  }
  if (!response.ok) {
    throw httpError(i18n.t("errors.loadProduct"), response);
  }
  return response.json();
}
