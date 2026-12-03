import type { Actor, RecordsTarget } from "./types";

// An actor as a record's header names them, which is how the records page finds what was done for them
export function actorKey(actor: Actor): string {
  switch (actor.kind) {
    case "SHOPPER":
      return `shopper:${actor.id}`;
    case "ADMIN":
      return `admin:${actor.id}`;
    case "VISITOR":
      return "visitor";
    case "PROCESS":
      return `process:${actor.name}`;
  }
}

// The records page showing `target`, which keeps it in the address so it can be bookmarked
export function recordsPath(target: RecordsTarget): string {
  const params: Record<string, string> = target.kind === "correlation" ? { correlationId: target.id } : { actor: target.actor };
  return `/admin/records?${new URLSearchParams(params)}`;
}

// What `search`, a page's query string, asks the records page for, or null if it asks for nothing
export function recordsTargetIn(search: string): RecordsTarget | null {
  const params = new URLSearchParams(search);
  const correlationId = params.get("correlationId")?.trim() ?? "";
  const actor = params.get("actor")?.trim() ?? "";
  if (correlationId !== "") {
    return { kind: "correlation", id: correlationId };
  }
  return actor === "" ? null : { kind: "actor", actor };
}
