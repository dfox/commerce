import { useTranslation } from "react-i18next";

// The kinds of entity whose log the server gives, as they're named in its paths
export type EntityKind = "products" | "attributes" | "families" | "showcases" | "carts" | "checkouts" | "orders" | "reservations";

export const ENTITY_KINDS: EntityKind[] = ["products", "attributes", "families", "showcases", "carts", "checkouts", "orders", "reservations"];

export type EntityTarget = { kind: EntityKind; id: string };

// The entity log page showing `target`, which keeps it in the address so it can be bookmarked
export function entityLogPath({ kind, id }: EntityTarget): string {
  return `/admin/log?${new URLSearchParams({ kind, id })}`;
}

// The entity that `search`, a page's query string, names, or null if it names none
export function entityTargetIn(search: string): EntityTarget | null {
  const params = new URLSearchParams(search);
  const kind = ENTITY_KINDS.find((known) => known === params.get("kind"));
  const id = params.get("id")?.trim() ?? "";
  return kind === undefined || id === "" ? null : { kind, id };
}

// A short ID that links to its entity's log
export function EntityLink({ target }: { target: EntityTarget }) {
  const { t } = useTranslation();
  const short = target.id.slice(0, 8);

  return (
    <a
      href={entityLogPath(target)}
      className="text-ink hover:text-accent"
      title={target.id}
      aria-label={t("entityLog.openLog", { kind: t(`entityLog.kindNames.${target.kind}`), id: short })}
    >
      <code>{short}</code>
    </a>
  );
}
