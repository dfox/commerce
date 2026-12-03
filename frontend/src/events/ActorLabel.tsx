import { useTranslation } from "react-i18next";
import type { Actor } from "./types";

// Who an event was for, with the subscription or job that wrote it under it. An ID is shortened, as
// an entity's is, with the whole of it in its title.
export function ActorLabel({ actor, via }: { actor: Actor | null; via: string | null }) {
  const { t } = useTranslation();

  return (
    <span className="flex flex-col gap-0.5">
      <span>
        <ActorName actor={actor} />
      </span>
      {via !== null && <span className="text-xs text-muted">{t("eventLog.actor.via", { name: via })}</span>}
    </span>
  );
}

function ActorName({ actor }: { actor: Actor | null }) {
  const { t } = useTranslation();

  if (actor === null) {
    return <span className="text-muted">{t("eventLog.actor.unknown")}</span>;
  }
  switch (actor.kind) {
    case "SHOPPER":
    case "ADMIN":
      return (
        <>
          {t(`eventLog.actor.${actor.kind}`)} <code title={actor.id}>{actor.id.slice(0, 8)}</code>
        </>
      );
    case "VISITOR":
      return <>{t("eventLog.actor.VISITOR")}</>;
    case "PROCESS":
      return <code>{actor.name}</code>;
  }
}
