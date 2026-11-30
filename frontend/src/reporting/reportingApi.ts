import { httpError } from "../apiError";
import i18n, { apiFetch } from "../i18n";
import { pagePath } from "../paging";
import type { Page } from "../types";
import type { ProductSales, SalesSummary } from "./types";

export async function fetchSales(after: string | null, signal?: AbortSignal): Promise<Page<ProductSales>> {
  const response = await apiFetch(pagePath("/admin/sales", after), { signal });
  if (!response.ok) {
    throw httpError(i18n.t("errors.loadSales"), response);
  }
  return response.json();
}

export async function fetchSummary(signal?: AbortSignal): Promise<SalesSummary> {
  const response = await apiFetch("/admin/sales/summary", { signal });
  if (!response.ok) {
    throw httpError(i18n.t("errors.loadSales"), response);
  }
  return response.json();
}

export async function rebuildSales(): Promise<void> {
  const response = await apiFetch("/admin/sales/rebuild", { method: "POST" });
  if (!response.ok) {
    throw httpError(i18n.t("errors.rebuildSales"), response);
  }
}

/** The revenue's total, sent on connecting and again whenever it changes */
export function openRevenue(): EventSource {
  return new EventSource("/admin/revenue");
}
