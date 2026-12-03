import { useState } from "react";
import { ACTIONS, NUMBER, TABLE, TD, TH } from "../ui/ui";
import { useTranslation } from "react-i18next";
import { ActionButton } from "../ui/ActionButton";
import type { EntityTarget } from "./types";
import { EventDetails } from "./EventDetails";
import { ActorLabel } from "./ActorLabel";
import { CorrelationLink } from "./CorrelationLink";
import { ShowMore } from "../ui/ShowMore";
import { usePagedList } from "../usePagedList";
import { fetchEntityEvents } from "./eventsApi";
import i18n from "../i18n";
import { VersionPanel } from "./VersionPanel";

export function EntityHistory({ target, onError }: { target: EntityTarget; onError: (message: string) => void }) {
  const { t } = useTranslation();
  const [reloads, setReloads] = useState(0);
  const list = usePagedList(
    (after: string | null, signal?: AbortSignal) => fetchEntityEvents(target, after, signal),
    reloads,
    onError,
  );
  const { state } = list;
  const [selected, setSelected] = useState<number | null>(null);
  const latest = state.status === "loaded" ? (state.items[0]?.sequenceNumber ?? null) : null;
  // Until one is chosen, the entity is shown as it is now
  const shown = selected ?? latest;

  return (
    <div className="grid grid-cols-1 gap-12 lg:grid-cols-[minmax(0,3fr)_minmax(0,2fr)]">
      <div className="flex min-w-0 flex-col gap-4">
        <div className={ACTIONS}>
          <ActionButton variant="small" onClick={() => setReloads((count) => count + 1)}>{t("entityLog.reload")}</ActionButton>
        </div>
        {state.status === "loading" && <p>{t("loading")}</p>}
        {state.status === "error" && <p>{state.message}</p>}
        {state.status === "loaded" && (
          <div className="overflow-auto lg:max-h-[calc(100dvh-16rem)]" tabIndex={0} aria-label={t("entityLog.eventsOf", { id: target.id.slice(0, 8) })}>
            <table className={TABLE}>
              <thead>
                <tr>
                  <th scope="col" className={`${TH} ${NUMBER}`}>{t("eventLog.sequence")}</th>
                  <th scope="col" className={TH}>{t("eventLog.time")}</th>
                  <th scope="col" className={TH}>{t("eventLog.event")}</th>
                  <th scope="col" className={TH}>{t("eventLog.actor.title")}</th>
                  <th scope="col" className={TH}>{t("eventLog.correlation")}</th>
                  <th scope="col" className={TH}>{t("eventLog.details.title")}</th>
                  <th scope="col" className={TH}><span className="sr-only">{t("products.actions")}</span></th>
                </tr>
              </thead>
              <tbody>
                {state.items.map((event) => (
                  <tr key={event.sequenceNumber} className={event.sequenceNumber === shown ? "bg-surface" : undefined}>
                    <td className={`${TD} ${NUMBER}`}>{event.sequenceNumber}</td>
                    <td className={TD}>{new Date(event.createdAt).toLocaleString(i18n.language)}</td>
                    <td className={TD}>{event.type}</td>
                    <td className={TD}><ActorLabel actor={event.actor} via={event.via} /></td>
                    <td className={TD}>{event.correlationId !== null && <CorrelationLink id={event.correlationId} />}</td>
                    <td className={TD}><EventDetails event={event} /></td>
                    <td className={TD}>
                      <ActionButton
                        variant="small"
                        className="aria-pressed:border-ink aria-pressed:font-semibold"
                        aria-pressed={event.sequenceNumber === shown}
                        aria-label={t("entityLog.showVersion", { version: event.sequenceNumber })}
                        onClick={() => setSelected(event.sequenceNumber)}
                      >
                        {t("entityLog.show")}
                      </ActionButton>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
        <ShowMore list={list} label={t("paging.showMoreEvents")} />
      </div>
      {/* Keyed, so another version, or the same one read again, shows as loading rather than as the one before */}
      {shown !== null && (
        <VersionPanel key={`${shown}-${reloads}`} target={target} version={shown} reloads={reloads} onError={onError} />
      )}
    </div>
  );
}
