import { HEADING } from "../ui/ui";
import { useTranslation } from "react-i18next";
import type { EntityTarget } from "./types";
import { fetchEntityVersion } from "./eventsApi";
import i18n from "../i18n";
import { useLoad } from "../useLoad";
import { VersionDetails } from "./VersionDetails";

// Loads the version whenever another is chosen, or the log is reloaded, so the server stays the
// source of truth
export function VersionPanel({
  target,
  version,
  reloads,
  onError,
}: {
  target: EntityTarget;
  version: number;
  reloads: number;
  onError: (message: string) => void;
}) {
  const { t } = useTranslation();
  // Null when nothing is left of the entity at that version, as when a cart expires. It depends on
  // the target's kind and ID, since the page makes a new target object each time it renders, and
  // an error band showing renders it, which would load again, fail again and so on
  const { state } = useLoad(
    (signal) => fetchEntityVersion(target, version, signal),
    [target.kind, target.id, version, reloads, i18n.language],
    onError,
  );

  return (
    <div className="flex min-w-0 flex-col gap-4 self-start bg-surface p-6">
      <h3 role="status" className={HEADING}>{t("entityLog.atVersion", { version })}</h3>
      {state.status === "loading" && <p>{t("loading")}</p>}
      {state.status === "error" && <p>{state.message}</p>}
      {state.status === "loaded" &&
        (state.value === null ? <p>{t("entityLog.nothingLeft")}</p> : <VersionDetails entity={state.value} />)}
    </div>
  );
}
