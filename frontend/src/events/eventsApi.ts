import { httpError } from "../apiError";
import i18n, { apiFetch } from "../i18n";
import { pagePath } from "../paging";
import type { Page } from "../types";
import type { EntityTarget, EntityVersion, EventData, RecordsTarget, TopicRecord } from "./types";

function entityPath({ kind, id }: EntityTarget): string {
  return `/admin/entities/${kind}/${encodeURIComponent(id)}`;
}

// A 404 means there's no such entity, which is worth saying plainly, since a mistyped ID is one
export async function fetchEntityEvents(target: EntityTarget, after: string | null, signal?: AbortSignal): Promise<Page<EventData>> {
  const response = await apiFetch(pagePath(`${entityPath(target)}/events`, after), { signal });
  if (response.status === 404) {
    throw new Error(i18n.t("entityLog.notFound", { kind: i18n.t(`entityLog.kindNames.${target.kind}`) }));
  }
  if (!response.ok) {
    throw httpError(i18n.t("errors.loadEntityLog"), response);
  }
  return response.json();
}

// The version is one of the entity's own, so a 404 means nothing is left of it there
export async function fetchEntityVersion(target: EntityTarget, version: number, signal?: AbortSignal): Promise<EntityVersion | null> {
  const response = await apiFetch(`${entityPath(target)}/versions/${version}`, { signal });
  if (response.status === 404) {
    return null;
  }
  if (!response.ok) {
    throw httpError(i18n.t("errors.loadEntityVersion"), response);
  }
  return response.json();
}

function recordsPathOf(target: RecordsTarget): string {
  return target.kind === "correlation"
    ? `/admin/correlations/${encodeURIComponent(target.id)}/records`
    : `/admin/actors/${encodeURIComponent(target.actor)}/records`;
}

// A correlation ID or actor with no records gives an empty page, and one that can't be read is a 400
export async function fetchRecords(target: RecordsTarget, after: string | null, signal?: AbortSignal): Promise<Page<TopicRecord>> {
  const response = await apiFetch(pagePath(recordsPathOf(target), after), { signal });
  if (!response.ok) {
    throw httpError(i18n.t("errors.loadRecords"), response);
  }
  return response.json();
}

/** Every domain event as it happens, after the most recent ones, which it sends again on reconnecting */
export function openEvents(): EventSource {
  return new EventSource("/events");
}
