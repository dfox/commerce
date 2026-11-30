import { httpError, responseError } from "../../apiError";
import i18n, { apiFetch } from "../../i18n";
import { pagePath } from "../../paging";
import type { Page } from "../../types";
import type { Order } from "./types";

export async function fetchOrders(after: string | null, signal?: AbortSignal): Promise<Page<Order>> {
  const response = await apiFetch(pagePath("/admin/orders", after), { signal });
  if (!response.ok) {
    throw httpError(i18n.t("errors.loadOrders"), response);
  }
  return response.json();
}

export async function startReturn(
  orderId: string,
  requestId: string,
  lines: { productId: string; quantity: number }[],
): Promise<void> {
  const response = await apiFetch(`/admin/orders/${orderId}/returns`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ requestId, lines }),
  });
  if (!response.ok) {
    throw await responseError(response, i18n.t("errors.startReturn"));
  }
}
