import { httpError, responseError } from "../apiError";
import i18n, { apiFetch } from "../i18n";
import { pagePath } from "../paging";
import type { Page } from "../types";
import type { DeadLetter, Messaging, ProductVersion, ReplayRun, Subscription } from "./types";

export async function fetchProductHistory(productId: string, after: string | null, signal?: AbortSignal): Promise<Page<ProductVersion>> {
  const response = await apiFetch(pagePath(`/admin/products/${productId}/history`, after), { signal });
  if (!response.ok) {
    throw httpError(i18n.t("errors.loadHistory"), response);
  }
  return response.json();
}

export async function fetchDeadLetters(after: string | null, signal?: AbortSignal): Promise<Page<DeadLetter>> {
  const response = await apiFetch(pagePath("/admin/dead-letters", after), { signal });
  if (!response.ok) {
    throw httpError(i18n.t("errors.loadDeadLetters"), response);
  }
  return response.json();
}

export async function replayDeadLetter(id: string): Promise<void> {
  const response = await apiFetch(`/admin/dead-letters/${id}/replay`, { method: "POST" });
  if (!response.ok) {
    throw await responseError(response, i18n.t("errors.replayDeadLetter"));
  }
}

export async function dismissDeadLetter(id: string, reason: string): Promise<void> {
  const response = await apiFetch(`/admin/dead-letters/${id}/dismiss`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ reason }),
  });
  if (!response.ok) {
    throw await responseError(response, i18n.t("errors.dismissDeadLetter"));
  }
}

/** Every subscription, with how many dead letters it has waiting */
export async function fetchSubscriptions(signal: AbortSignal): Promise<Subscription[]> {
  const response = await apiFetch("/admin/subscriptions", { signal });
  if (!response.ok) {
    throw httpError(i18n.t("errors.loadDeadLetterCounts"), response);
  }
  const messaging: Messaging = await response.json();
  return messaging.subscriptions;
}

/** Replays every dead letter waiting for `subscription` */
export async function replayDeadLetters(subscription: string): Promise<ReplayRun> {
  const response = await apiFetch(`/admin/subscriptions/${encodeURIComponent(subscription)}/replay`, {
    method: "POST",
  });
  if (!response.ok) {
    throw await responseError(response, i18n.t("errors.replayAll"));
  }
  return response.json();
}
