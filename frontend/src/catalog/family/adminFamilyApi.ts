import { httpError, responseError } from "../../apiError";
import i18n, { apiFetch } from "../../i18n";
import type { Translations } from "../product/types";
import type { AdminFamily, FamilyValue, NewVariant } from "./types";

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
