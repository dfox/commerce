import { httpError, responseError } from "../../apiError";
import i18n, { apiFetch } from "../../i18n";
import { pagePath } from "../../paging";
import type { Page } from "../../types";
import type { AdminProduct, ProductFields } from "./types";

export async function fetchAdminProducts(
  after: string | null,
  query: string,
  signal?: AbortSignal,
): Promise<Page<AdminProduct>> {
  const response = await apiFetch(pagePath("/admin/products", after, query), { signal });
  if (!response.ok) {
    throw httpError(i18n.t("errors.loadProducts"), response);
  }
  return response.json();
}

// The product being edited can be on a page that isn't showing, so it's loaded on its own
export async function fetchAdminProduct(id: string, signal?: AbortSignal): Promise<AdminProduct> {
  const response = await apiFetch(`/admin/products/${id}`, { signal });
  if (!response.ok) {
    throw httpError(i18n.t("errors.loadProducts"), response);
  }
  return response.json();
}

async function sendProduct(
  method: string,
  path: string,
  body: unknown,
  fallback: string,
): Promise<AdminProduct> {
  const response = await apiFetch(path, {
    method,
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(body),
  });
  if (!response.ok) {
    throw await responseError(response, fallback);
  }
  return response.json();
}

export function createProduct(sku: string, fields: ProductFields): Promise<AdminProduct> {
  return sendProduct("POST", "/admin/products", { sku, ...fields }, i18n.t("errors.createProduct"));
}

export function updateProduct(id: string, version: number, fields: ProductFields): Promise<AdminProduct> {
  return sendProduct(
    "PUT",
    `/admin/products/${id}`,
    { version, ...fields },
    i18n.t("errors.updateProduct"),
  );
}

export function addPhoto(id: string, version: number, photoId: string): Promise<AdminProduct> {
  return sendProduct("POST", `/admin/products/${id}/photos`, { version, photoId }, i18n.t("errors.addPhoto"));
}

export function removePhoto(id: string, version: number, photoId: string): Promise<AdminProduct> {
  return sendProduct(
    "POST",
    `/admin/products/${id}/photos/${photoId}/remove`,
    { version },
    i18n.t("errors.removePhoto"),
  );
}

export function reorderPhotos(id: string, version: number, photos: string[]): Promise<AdminProduct> {
  return sendProduct("PUT", `/admin/products/${id}/photos`, { version, photos }, i18n.t("errors.reorderPhotos"));
}

export function changeStock(id: string, change: "receive" | "remove", quantity: number): Promise<AdminProduct> {
  return sendProduct(
    "POST",
    `/admin/products/${id}/stock/${change}`,
    { quantity },
    i18n.t("errors.changeStock"),
  );
}
