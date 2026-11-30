import { httpError, responseError } from "../../apiError";
import i18n, { apiFetch } from "../../i18n";
import { loadPages, pagePath } from "../../paging";
import type { Page } from "../../types";
import type { Attribute } from "./types";

export async function fetchAttributes(after: string | null, signal?: AbortSignal): Promise<Page<Attribute>> {
  const response = await apiFetch(pagePath("/admin/attributes", after), { signal });
  if (!response.ok) {
    throw httpError(i18n.t("errors.loadAttributes"), response);
  }
  return response.json();
}

/** Every page of attributes, for picking from. A shop has few, unlike products or orders. */
export async function fetchEveryAttribute(signal?: AbortSignal): Promise<Attribute[]> {
  return (await loadPages((after) => fetchAttributes(after, signal), Infinity)).items;
}

async function sendAttribute(method: string, path: string, body: unknown, fallback: string): Promise<Attribute> {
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

export function createAttribute(names: Record<string, string>): Promise<Attribute> {
  return sendAttribute("POST", "/admin/attributes", { names }, i18n.t("errors.createAttribute"));
}

export function renameAttribute(id: string, version: number, names: Record<string, string>): Promise<Attribute> {
  return sendAttribute("PUT", `/admin/attributes/${id}`, { version, names }, i18n.t("errors.renameAttribute"));
}
